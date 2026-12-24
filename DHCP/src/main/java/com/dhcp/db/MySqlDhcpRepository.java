package com.dhcp.db;

import com.dhcp.model.LeaseRecord;
import com.dhcp.model.LeaseState;
import com.dhcp.model.SubnetConfig;
import com.dhcp.util.NetworkUtils;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * MySQL JDBC implementation of {@link DhcpRepository}.
 * Uses explicit transactions and InnoDB row-level locks ({@code SELECT ... FOR UPDATE})
 * to prevent duplicate IP allocation under concurrent DHCP requests.
 */
public final class MySqlDhcpRepository implements DhcpRepository {

    private static final Logger LOG = Logger.getLogger(MySqlDhcpRepository.class.getName());

    private static final String SUBNET_SELECT = """
            SELECT id, name, network_address, subnet_mask, prefix_length, router_ip,
                   dns_servers, domain_name, broadcast_address, lease_duration_sec,
                   offer_timeout_sec, is_active
            FROM subnets
            WHERE is_active = TRUE
            """;

    private static final String LEASE_COLUMNS = """
            id, subnet_id, ip_address, ip_int, state, mac_address, hostname,
            client_id, xid, offered_at, lease_start, lease_end, is_static_reservation
            """;

    private final DatabaseManager db;

    public MySqlDhcpRepository(DatabaseManager db) {
        this.db = db;
    }

    @Override
    public Optional<SubnetConfig> findSubnetForRequest(String giaddr, String defaultSubnetName) throws SQLException {
        try (Connection conn = db.openConnection()) {
            // If relayed via a router (giaddr != 0.0.0.0), match the subnet containing giaddr
            if (!NetworkUtils.isZeroIp(giaddr)) {
                try (PreparedStatement ps = conn.prepareStatement(SUBNET_SELECT);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        SubnetConfig subnet = mapSubnet(rs);
                        if (NetworkUtils.isInSubnet(giaddr, subnet.getNetworkAddress(), subnet.getSubnetMask())) {
                            return Optional.of(subnet);
                        }
                    }
                }
                return Optional.empty();
            }

            // Direct broadcast subnet lookup by configured default subnet name
            try (PreparedStatement ps = conn.prepareStatement(SUBNET_SELECT + " AND name = ? LIMIT 1")) {
                ps.setString(1, defaultSubnetName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Optional.of(mapSubnet(rs));
                    }
                }
            }
            return Optional.empty();
        }
    }

    @Override
    public Optional<LeaseRecord> allocateOffer(SubnetConfig subnet,
                                               String macAddress,
                                               String requestedIp,
                                               String hostname,
                                               String clientId,
                                               String xid) throws SQLException {
        return db.inTransaction(conn -> {
            long subnetId = subnet.getId();
            LeaseRecord candidate = null;

            // 1. Static MAC reservation has highest priority
            String reservedIp = findReservedIpForMac(conn, subnetId, macAddress);
            if (reservedIp != null) {
                candidate = lockLeaseByIp(conn, subnetId, reservedIp);
                if (candidate == null) {
                    candidate = insertReservedLeaseRow(conn, subnetId, reservedIp);
                } else if (candidate.getState() == LeaseState.DECLINED) {
                    candidate = null;
                }
            }

            // 2. Reuse existing OFFERED/LEASED/EXPIRED slot already associated with this MAC
            if (candidate == null) {
                candidate = lockExistingLeaseForMac(conn, subnetId, macAddress);
                if (candidate != null && isReservedForOtherMac(conn, subnetId, candidate.getIpAddress(), macAddress)) {
                    candidate = null;
                }
            }

            // 3. Honor client's Option 50 requested IP if valid and free
            if (candidate == null && requestedIp != null
                    && NetworkUtils.isInSubnet(requestedIp, subnet.getNetworkAddress(), subnet.getSubnetMask())) {
                LeaseRecord reqLease = lockLeaseByIp(conn, subnetId, requestedIp);
                if (reqLease != null
                        && !isReservedForOtherMac(conn, subnetId, requestedIp, macAddress)
                        && isAllocatableForMac(reqLease, macAddress)) {
                    candidate = reqLease;
                }
            }

            // 4. Pick lowest AVAILABLE non-reserved IP (InnoDB FOR UPDATE serializes concurrent offers)
            if (candidate == null) {
                candidate = lockNextAvailableLease(conn, subnetId, macAddress);
            }

            // 5. Fallback: reclaim oldest EXPIRED non-reserved IP
            if (candidate == null) {
                candidate = lockOldestExpiredLease(conn, subnetId, macAddress);
            }

            if (candidate == null) {
                return Optional.empty();
            }

            // Mark slot as OFFERED with bounded offer timeout
            String updateSql = """
                    UPDATE ip_leases
                    SET state = 'OFFERED',
                        mac_address = ?,
                        hostname = ?,
                        client_id = ?,
                        xid = ?,
                        offered_at = UTC_TIMESTAMP(),
                        lease_end = DATE_ADD(UTC_TIMESTAMP(), INTERVAL ? SECOND)
                    WHERE id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                ps.setString(1, macAddress);
                setNullableString(ps, 2, truncate(hostname, 128));
                setNullableString(ps, 3, truncate(clientId, 128));
                setNullableString(ps, 4, xid);
                ps.setInt(5, subnet.getOfferTimeoutSeconds());
                ps.setLong(6, candidate.getId());
                ps.executeUpdate();
            }

            return Optional.ofNullable(lockLeaseByIp(conn, subnetId, candidate.getIpAddress()));
        });
    }

    @Override
    public Optional<LeaseRecord> confirmLease(SubnetConfig subnet,
                                              String macAddress,
                                              String targetIp,
                                              String hostname,
                                              String clientId,
                                              String xid) throws SQLException {
        return db.inTransaction(conn -> {
            long subnetId = subnet.getId();
            if (!NetworkUtils.isInSubnet(targetIp, subnet.getNetworkAddress(), subnet.getSubnetMask())) {
                return Optional.empty();
            }

            if (isReservedForOtherMac(conn, subnetId, targetIp, macAddress)) {
                return Optional.empty();
            }

            LeaseRecord existing = lockLeaseByIp(conn, subnetId, targetIp);
            if (existing == null) {
                return Optional.empty();
            }

            if (existing.getState() == LeaseState.DECLINED) {
                return Optional.empty();
            }

            // Reject if actively OFFERED or LEASED to a different MAC address
            boolean heldByOther = (existing.getState() == LeaseState.OFFERED
                    || existing.getState() == LeaseState.LEASED)
                    && existing.getMacAddress() != null
                    && !existing.getMacAddress().equalsIgnoreCase(macAddress);
            if (heldByOther) {
                return Optional.empty();
            }

            String updateSql = """
                    UPDATE ip_leases
                    SET state = 'LEASED',
                        mac_address = ?,
                        hostname = COALESCE(?, hostname),
                        client_id = COALESCE(?, client_id),
                        xid = ?,
                        lease_start = UTC_TIMESTAMP(),
                        lease_end = DATE_ADD(UTC_TIMESTAMP(), INTERVAL ? SECOND)
                    WHERE id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(updateSql)) {
                ps.setString(1, macAddress);
                setNullableString(ps, 2, truncate(hostname, 128));
                setNullableString(ps, 3, truncate(clientId, 128));
                setNullableString(ps, 4, xid);
                ps.setInt(5, subnet.getLeaseDurationSeconds());
                ps.setLong(6, existing.getId());
                ps.executeUpdate();
            }

            return Optional.ofNullable(lockLeaseByIp(conn, subnetId, targetIp));
        });
    }

    @Override
    public boolean releaseLease(SubnetConfig subnet,
                                String macAddress,
                                String ipAddress,
                                String xid) throws SQLException {
        return db.inTransaction(conn -> {
            LeaseRecord existing = lockLeaseByIp(conn, subnet.getId(), ipAddress);
            if (existing == null) {
                return false;
            }
            if (existing.getMacAddress() == null || !existing.getMacAddress().equalsIgnoreCase(macAddress)) {
                return false;
            }
            if (existing.getState() != LeaseState.LEASED && existing.getState() != LeaseState.OFFERED) {
                return false;
            }

            String sql = """
                    UPDATE ip_leases
                    SET state = 'AVAILABLE',
                        mac_address = NULL,
                        hostname = NULL,
                        client_id = NULL,
                        xid = NULL,
                        offered_at = NULL,
                        lease_start = NULL,
                        lease_end = NULL
                    WHERE id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, existing.getId());
                ps.executeUpdate();
            }
            return true;
        });
    }

    @Override
    public boolean markDeclined(SubnetConfig subnet,
                                String macAddress,
                                String ipAddress,
                                String xid) throws SQLException {
        return db.inTransaction(conn -> {
            LeaseRecord existing = lockLeaseByIp(conn, subnet.getId(), ipAddress);
            if (existing == null) {
                return false;
            }
            String sql = """
                    UPDATE ip_leases
                    SET state = 'DECLINED',
                        mac_address = ?,
                        xid = ?,
                        offered_at = NULL,
                        lease_start = NULL,
                        lease_end = NULL
                    WHERE id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, macAddress);
                setNullableString(ps, 2, xid);
                ps.setLong(3, existing.getId());
                ps.executeUpdate();
            }
            return true;
        });
    }

    @Override
    public int reapExpiredLeases() throws SQLException {
        return db.inTransaction(conn -> {
            int updatedOffers;
            int updatedLeases;

            // Expired OFFERED slots return to AVAILABLE immediately
            String expireOffers = """
                    UPDATE ip_leases
                    SET state = 'AVAILABLE',
                        mac_address = NULL,
                        hostname = NULL,
                        client_id = NULL,
                        xid = NULL,
                        offered_at = NULL,
                        lease_end = NULL
                    WHERE state = 'OFFERED'
                      AND lease_end IS NOT NULL
                      AND lease_end <= UTC_TIMESTAMP()
                    """;
            try (PreparedStatement ps = conn.prepareStatement(expireOffers)) {
                updatedOffers = ps.executeUpdate();
            }

            // Expired LEASED slots transition to EXPIRED (preserving MAC hint for renewal stability)
            String expireLeases = """
                    UPDATE ip_leases
                    SET state = 'EXPIRED'
                    WHERE state = 'LEASED'
                      AND lease_end IS NOT NULL
                      AND lease_end <= UTC_TIMESTAMP()
                    """;
            try (PreparedStatement ps = conn.prepareStatement(expireLeases)) {
                updatedLeases = ps.executeUpdate();
            }

            int total = updatedOffers + updatedLeases;
            if (total > 0) {
                insertAudit(conn, null, "EXPIRE", null, null, null, null, null,
                        "Reaped " + updatedOffers + " expired offer(s) and " + updatedLeases + " expired lease(s)");
            }
            return total;
        });
    }

    @Override
    public void logEvent(Long subnetId,
                         String eventType,
                         String xid,
                         String macAddress,
                         String ipAddress,
                         String giaddr,
                         String clientHostname,
                         String message) {
        try (Connection conn = db.openConnection()) {
            insertAudit(conn, subnetId, eventType, xid, macAddress, ipAddress, giaddr, clientHostname, message);
        } catch (SQLException e) {
            LOG.log(Level.WARNING, "Failed to persist audit log event [" + eventType + "]: " + e.getMessage());
        }
    }

    @Override
    public Map<LeaseState, Integer> getLeaseStateCounts(String subnetName) throws SQLException {
        Map<LeaseState, Integer> counts = new EnumMap<>(LeaseState.class);
        for (LeaseState state : LeaseState.values()) {
            counts.put(state, 0);
        }

        String sql = """
                SELECT l.state, COUNT(*) AS cnt
                FROM ip_leases l
                INNER JOIN subnets s ON s.id = l.subnet_id
                WHERE s.name = ?
                GROUP BY l.state
                """;
        try (Connection conn = db.openConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, subnetName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LeaseState state = LeaseState.valueOf(rs.getString("state"));
                    counts.put(state, rs.getInt("cnt"));
                }
            }
        }
        return counts;
    }

    @Override
    public int initializePoolRange(String subnetName, String startIp, String endIp) throws SQLException {
        long startVal = NetworkUtils.ipv4ToUnsignedInt(startIp);
        long endVal = NetworkUtils.ipv4ToUnsignedInt(endIp);
        if (endVal < startVal) {
            throw new IllegalArgumentException("End IP must be >= Start IP");
        }
        if ((endVal - startVal) > 4096) {
            throw new IllegalArgumentException("Refusing to initialize more than 4096 addresses at once");
        }

        return db.inTransaction(conn -> {
            SubnetConfig subnet;
            try (PreparedStatement ps = conn.prepareStatement(SUBNET_SELECT + " AND name = ? LIMIT 1")) {
                ps.setString(1, subnetName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("Subnet not found or inactive: " + subnetName);
                    }
                    subnet = mapSubnet(rs);
                }
            }

            if (!NetworkUtils.isInSubnet(startIp, subnet.getNetworkAddress(), subnet.getSubnetMask())
                    || !NetworkUtils.isInSubnet(endIp, subnet.getNetworkAddress(), subnet.getSubnetMask())) {
                throw new IllegalArgumentException("Pool range must belong to subnet "
                        + subnet.getNetworkAddress() + "/" + subnet.getPrefixLength());
            }

            int inserted = 0;
            String insertSql = """
                    INSERT IGNORE INTO ip_leases (subnet_id, ip_address, ip_int, state, is_static_reservation)
                    VALUES (?, ?, ?, 'AVAILABLE', FALSE)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                for (long ipVal = startVal; ipVal <= endVal; ipVal++) {
                    String ip = NetworkUtils.unsignedIntToIpv4(ipVal);
                    ps.setLong(1, subnet.getId());
                    ps.setString(2, ip);
                    ps.setLong(3, ipVal);
                    inserted += ps.executeUpdate();
                }
            }
            return inserted;
        });
    }

    private String findReservedIpForMac(Connection conn, long subnetId, String macAddress) throws SQLException {
        String sql = """
                SELECT reserved_ip
                FROM mac_reservations
                WHERE subnet_id = ? AND mac_address = ? AND is_active = TRUE
                LIMIT 1
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, macAddress);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString("reserved_ip") : null;
            }
        }
    }

    private boolean isReservedForOtherMac(Connection conn, long subnetId, String ip, String macAddress)
            throws SQLException {
        String sql = """
                SELECT mac_address
                FROM mac_reservations
                WHERE subnet_id = ? AND reserved_ip = ? AND is_active = TRUE
                LIMIT 1
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, ip);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String reservedMac = rs.getString("mac_address");
                    return !reservedMac.equalsIgnoreCase(macAddress);
                }
                return false;
            }
        }
    }

    private LeaseRecord insertReservedLeaseRow(Connection conn, long subnetId, String ip) throws SQLException {
        String sql = """
                INSERT IGNORE INTO ip_leases (subnet_id, ip_address, ip_int, state, is_static_reservation)
                VALUES (?, ?, ?, 'AVAILABLE', TRUE)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, ip);
            ps.setLong(3, NetworkUtils.ipv4ToUnsignedInt(ip));
            ps.executeUpdate();
        }
        return lockLeaseByIp(conn, subnetId, ip);
    }

    private LeaseRecord lockLeaseByIp(Connection conn, long subnetId, String ip) throws SQLException {
        String sql = "SELECT " + LEASE_COLUMNS + " FROM ip_leases WHERE subnet_id = ? AND ip_address = ? FOR UPDATE";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, ip);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLease(rs) : null;
            }
        }
    }

    private LeaseRecord lockExistingLeaseForMac(Connection conn, long subnetId, String macAddress)
            throws SQLException {
        String sql = "SELECT " + LEASE_COLUMNS + """
                 FROM ip_leases
                 WHERE subnet_id = ?
                   AND mac_address = ?
                   AND state IN ('OFFERED', 'LEASED', 'EXPIRED')
                 ORDER BY FIELD(state, 'LEASED', 'OFFERED', 'EXPIRED'), lease_end DESC
                 LIMIT 1
                 FOR UPDATE
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, macAddress);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLease(rs) : null;
            }
        }
    }

    private LeaseRecord lockNextAvailableLease(Connection conn, long subnetId, String macAddress)
            throws SQLException {
        String sql = "SELECT " + LEASE_COLUMNS + """
                 FROM ip_leases l
                 WHERE l.subnet_id = ?
                   AND l.state = 'AVAILABLE'
                   AND NOT EXISTS (
                       SELECT 1 FROM mac_reservations r
                       WHERE r.subnet_id = l.subnet_id
                         AND r.reserved_ip = l.ip_address
                         AND r.is_active = TRUE
                         AND r.mac_address <> ?
                   )
                 ORDER BY l.ip_int ASC
                 LIMIT 1
                 FOR UPDATE
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, macAddress);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLease(rs) : null;
            }
        }
    }

    private LeaseRecord lockOldestExpiredLease(Connection conn, long subnetId, String macAddress)
            throws SQLException {
        String sql = "SELECT " + LEASE_COLUMNS + """
                 FROM ip_leases l
                 WHERE l.subnet_id = ?
                   AND l.state = 'EXPIRED'
                   AND NOT EXISTS (
                       SELECT 1 FROM mac_reservations r
                       WHERE r.subnet_id = l.subnet_id
                         AND r.reserved_ip = l.ip_address
                         AND r.is_active = TRUE
                         AND r.mac_address <> ?
                   )
                 ORDER BY l.lease_end ASC, l.ip_int ASC
                 LIMIT 1
                 FOR UPDATE
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, subnetId);
            ps.setString(2, macAddress);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLease(rs) : null;
            }
        }
    }

    private boolean isAllocatableForMac(LeaseRecord lease, String macAddress) {
        if (lease.getState() == LeaseState.AVAILABLE || lease.getState() == LeaseState.EXPIRED) {
            return true;
        }
        return (lease.getState() == LeaseState.OFFERED || lease.getState() == LeaseState.LEASED)
                && lease.getMacAddress() != null
                && lease.getMacAddress().equalsIgnoreCase(macAddress);
    }

    private void insertAudit(Connection conn,
                             Long subnetId,
                             String eventType,
                             String xid,
                             String macAddress,
                             String ipAddress,
                             String giaddr,
                             String clientHostname,
                             String message) throws SQLException {
        String sql = """
                INSERT INTO audit_logs
                    (subnet_id, event_type, xid, mac_address, ip_address, giaddr, client_hostname, message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            if (subnetId == null) {
                ps.setNull(1, Types.BIGINT);
            } else {
                ps.setLong(1, subnetId);
            }
            ps.setString(2, truncate(eventType, 24));
            setNullableString(ps, 3, truncate(xid, 10));
            setNullableString(ps, 4, truncate(macAddress, 17));
            setNullableString(ps, 5, truncate(ipAddress, 15));
            setNullableString(ps, 6, truncate(giaddr, 15));
            setNullableString(ps, 7, truncate(clientHostname, 128));
            ps.setString(8, truncate(message, 512));
            ps.executeUpdate();
        }
    }

    private static SubnetConfig mapSubnet(ResultSet rs) throws SQLException {
        List<String> dnsList = NetworkUtils.parseIpList(rs.getString("dns_servers"));
        return new SubnetConfig(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("network_address"),
                rs.getString("subnet_mask"),
                rs.getInt("prefix_length"),
                rs.getString("router_ip"),
                dnsList,
                rs.getString("domain_name"),
                rs.getString("broadcast_address"),
                rs.getInt("lease_duration_sec"),
                rs.getInt("offer_timeout_sec"),
                rs.getBoolean("is_active")
        );
    }

    private static LeaseRecord mapLease(ResultSet rs) throws SQLException {
        return new LeaseRecord(
                rs.getLong("id"),
                rs.getLong("subnet_id"),
                rs.getString("ip_address"),
                rs.getLong("ip_int"),
                LeaseState.valueOf(rs.getString("state")),
                rs.getString("mac_address"),
                rs.getString("hostname"),
                rs.getString("client_id"),
                rs.getString("xid"),
                toInstant(rs.getTimestamp("offered_at")),
                toInstant(rs.getTimestamp("lease_start")),
                toInstant(rs.getTimestamp("lease_end")),
                rs.getBoolean("is_static_reservation")
        );
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null || value.isBlank()) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
