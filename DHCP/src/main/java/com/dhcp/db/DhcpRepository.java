package com.dhcp.db;

import com.dhcp.model.LeaseRecord;
import com.dhcp.model.LeaseState;
import com.dhcp.model.SubnetConfig;

import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;

/**
 * Persistence contract for DHCP subnets, leases, static reservations, and audit logs.
 */
public interface DhcpRepository {

    Optional<SubnetConfig> findSubnetForRequest(String giaddr, String defaultSubnetName) throws SQLException;

    Optional<LeaseRecord> allocateOffer(SubnetConfig subnet,
                                        String macAddress,
                                        String requestedIp,
                                        String hostname,
                                        String clientId,
                                        String xid) throws SQLException;

    Optional<LeaseRecord> confirmLease(SubnetConfig subnet,
                                       String macAddress,
                                       String targetIp,
                                       String hostname,
                                       String clientId,
                                       String xid) throws SQLException;

    boolean releaseLease(SubnetConfig subnet,
                         String macAddress,
                         String ipAddress,
                         String xid) throws SQLException;

    boolean markDeclined(SubnetConfig subnet,
                         String macAddress,
                         String ipAddress,
                         String xid) throws SQLException;

    int reapExpiredLeases() throws SQLException;

    void logEvent(Long subnetId,
                  String eventType,
                  String xid,
                  String macAddress,
                  String ipAddress,
                  String giaddr,
                  String clientHostname,
                  String message);

    Map<LeaseState, Integer> getLeaseStateCounts(String subnetName) throws SQLException;

    int initializePoolRange(String subnetName, String startIp, String endIp) throws SQLException;
}
