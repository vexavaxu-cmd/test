package com.dhcp;

import com.dhcp.codec.DhcpCodecException;
import com.dhcp.codec.DhcpOptionCode;
import com.dhcp.codec.DhcpPacketCodec;
import com.dhcp.config.ServerConfig;
import com.dhcp.db.DhcpRepository;
import com.dhcp.lease.LeaseDecision;
import com.dhcp.lease.LeaseManager;
import com.dhcp.model.DhcpMessageType;
import com.dhcp.model.DhcpPacket;
import com.dhcp.model.LeaseRecord;
import com.dhcp.model.LeaseState;
import com.dhcp.model.SubnetConfig;
import com.dhcp.util.NetworkUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Pure Java zero-dependency unit test runner verifying NetworkUtils,
 * RFC 2131 byte-level packet codec, and LeaseManager state machine behavior.
 */
public final class SelfTestRunner {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testNetworkUtils();
        testCodecRoundTripAndValidation();
        testDoraLifecycle();
        testServerIdFilteringAndNak();
        testReleaseAndDecline();
        testStaticReservation();
        testConcurrentDiscoverAllocation();
        testVpcsUnicastOfferEchoesOptions();
        System.out.println("ALL " + passed + " TEST ASSERTIONS PASSED.");
    }

    private static void testNetworkUtils() {
        assertEquals("52:54:00:12:34:56",
                NetworkUtils.bytesToMac(NetworkUtils.macToBytes("52-54-00-12-34-56"), 6),
                "MAC normalize");
        assertEquals("192.168.50.100",
                NetworkUtils.unsignedIntToIpv4(NetworkUtils.ipv4ToUnsignedInt("192.168.50.100")),
                "IPv4 unsigned int round-trip");
        assertTrue(NetworkUtils.isInSubnet("192.168.50.123", "192.168.50.0", "255.255.255.0"),
                "IP in subnet");
        assertTrue(!NetworkUtils.isInSubnet("192.168.51.10", "192.168.50.0", "255.255.255.0"),
                "IP outside subnet");
        assertEquals(24, NetworkUtils.maskToPrefixLength("255.255.255.0"), "Prefix length /24");
    }

    private static void testCodecRoundTripAndValidation() throws Exception {
        DhcpPacket orig = new DhcpPacket();
        orig.setOp(DhcpPacket.OP_BOOTREQUEST);
        orig.setHtype(DhcpPacket.HTYPE_ETHERNET);
        orig.setHlen(DhcpPacket.HLEN_ETHERNET);
        orig.setXid(0xDEADBEEF);
        orig.setFlags(DhcpPacket.FLAG_BROADCAST);
        orig.setChaddr(NetworkUtils.macToBytes("AA:BB:CC:DD:EE:FF"));
        DhcpPacketCodec.putMessageType(orig, DhcpMessageType.DISCOVER);
        DhcpPacketCodec.putIpOption(orig, DhcpOptionCode.REQUESTED_IP_ADDRESS, "192.168.50.105");
        DhcpPacketCodec.putStringOption(orig, DhcpOptionCode.HOST_NAME, "ubuntu-client");

        byte[] raw = DhcpPacketCodec.encode(orig);
        assertTrue(raw.length >= DhcpPacketCodec.MIN_RESPONSE_SIZE, "Encoded size >= 300 bytes");

        DhcpPacket decoded = DhcpPacketCodec.decode(raw, raw.length);
        assertEquals(DhcpPacket.OP_BOOTREQUEST, decoded.getOp(), "Decoded op");
        assertEquals(0xDEADBEEF, decoded.getXid(), "Decoded xid");
        assertTrue(decoded.isBroadcastFlagSet(), "Broadcast flag preserved");
        assertEquals("AA:BB:CC:DD:EE:FF", decoded.getClientMac(), "Decoded MAC");
        assertEquals(DhcpMessageType.DISCOVER, decoded.getMessageType(), "Decoded message type");
        assertEquals("192.168.50.105", DhcpPacketCodec.getRequestedIp(decoded), "Decoded requested IP");
        assertEquals("ubuntu-client", DhcpPacketCodec.getHostname(decoded), "Decoded hostname");

        // Malformed magic cookie must fail
        byte[] badCookie = Arrays.copyOf(raw, raw.length);
        badCookie[236] = 0x00;
        expectCodecError(badCookie, badCookie.length, "Bad magic cookie rejected");

        // Too-short packet must fail
        expectCodecError(new byte[100], 100, "Truncated packet rejected");
    }

    private static void testDoraLifecycle() throws Exception {
        InMemoryRepository repo = new InMemoryRepository();
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        // 1. DISCOVER -> OFFER
        DhcpPacket discover = clientPacket(DhcpMessageType.DISCOVER, "02:00:00:00:00:01", 0x11223344,
                "0.0.0.0", null, null, "host-1");
        LeaseDecision offerDecision = manager.handlePacket(discover);
        assertTrue(offerDecision.hasResponse(), "OFFER generated");
        DhcpPacket offer = offerDecision.getResponsePacket();
        assertEquals(DhcpMessageType.OFFER, offer.getMessageType(), "Reply is OFFER");
        assertEquals("192.168.50.100", offer.getYiaddr(), "First pool IP offered");
        assertEquals("192.168.50.10", DhcpPacketCodec.getServerIdentifier(offer), "Server ID set");
        assertEquals(LeaseState.OFFERED, repo.stateOf("192.168.50.100"), "State persisted as OFFERED");

        // Encode/decode OFFER to verify wire format
        DhcpPacket wireOffer = DhcpPacketCodec.decode(DhcpPacketCodec.encode(offer),
                DhcpPacketCodec.encode(offer).length);
        assertEquals("192.168.50.100", wireOffer.getYiaddr(), "Wire OFFER yiaddr intact");

        // 2. REQUEST -> ACK
        DhcpPacket request = clientPacket(DhcpMessageType.REQUEST, "02:00:00:00:00:01", 0x11223344,
                "0.0.0.0", "192.168.50.100", "192.168.50.10", "host-1");
        LeaseDecision ackDecision = manager.handlePacket(request);
        assertTrue(ackDecision.hasResponse(), "ACK generated");
        DhcpPacket ack = ackDecision.getResponsePacket();
        assertEquals(DhcpMessageType.ACK, ack.getMessageType(), "Reply is ACK");
        assertEquals("192.168.50.100", ack.getYiaddr(), "Leased IP in ACK");
        assertEquals(LeaseState.LEASED, repo.stateOf("192.168.50.100"), "State persisted as LEASED");
        assertTrue(repo.events.contains("DISCOVER") && repo.events.contains("OFFER")
                && repo.events.contains("REQUEST") && repo.events.contains("ACK"), "Audit events logged");
    }

    private static void testServerIdFilteringAndNak() {
        InMemoryRepository repo = new InMemoryRepository();
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        // REQUEST for a different DHCP server must be silently ignored (RFC 2131 §4.3.2)
        DhcpPacket otherServerReq = clientPacket(DhcpMessageType.REQUEST, "02:00:00:00:00:02", 0x22222222,
                "0.0.0.0", "192.168.50.101", "192.168.50.99", "host-2");
        assertTrue(!manager.handlePacket(otherServerReq).hasResponse(), "REQUEST for other server ignored");

        // REQUEST for IP outside pool must return DHCPNAK
        DhcpPacket badSubnetReq = clientPacket(DhcpMessageType.REQUEST, "02:00:00:00:00:02", 0x22222223,
                "0.0.0.0", "10.0.0.5", "192.168.50.10", "host-2");
        LeaseDecision nakDecision = manager.handlePacket(badSubnetReq);
        assertTrue(nakDecision.hasResponse(), "NAK generated for out-of-subnet request");
        assertEquals(DhcpMessageType.NAK, nakDecision.getResponsePacket().getMessageType(), "Reply is NAK");
        assertTrue(nakDecision.isForceBroadcast(), "NAK forces broadcast");
    }

    private static void testReleaseAndDecline() {
        InMemoryRepository repo = new InMemoryRepository();
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        // Acquire 192.168.50.100
        manager.handlePacket(clientPacket(DhcpMessageType.DISCOVER, "02:00:00:00:00:03", 0x33333333,
                "0.0.0.0", null, null, "host-3"));
        manager.handlePacket(clientPacket(DhcpMessageType.REQUEST, "02:00:00:00:00:03", 0x33333333,
                "0.0.0.0", "192.168.50.100", "192.168.50.10", "host-3"));
        assertEquals(LeaseState.LEASED, repo.stateOf("192.168.50.100"), "Lease active before release");

        // Spoofed RELEASE from wrong MAC must not free the IP
        manager.handlePacket(clientPacket(DhcpMessageType.RELEASE, "02:00:00:00:00:99", 0x33333334,
                "192.168.50.100", null, "192.168.50.10", "impostor"));
        assertEquals(LeaseState.LEASED, repo.stateOf("192.168.50.100"), "Spoofed RELEASE ignored");

        // Legitimate RELEASE frees IP to AVAILABLE
        LeaseDecision rel = manager.handlePacket(clientPacket(DhcpMessageType.RELEASE, "02:00:00:00:00:03",
                0x33333335, "192.168.50.100", null, "192.168.50.10", "host-3"));
        assertTrue(!rel.hasResponse(), "RELEASE sends no reply");
        assertEquals(LeaseState.AVAILABLE, repo.stateOf("192.168.50.100"), "Released IP is AVAILABLE");

        // DECLINE marks IP as DECLINED
        manager.handlePacket(clientPacket(DhcpMessageType.DECLINE, "02:00:00:00:00:04", 0x44444444,
                "0.0.0.0", "192.168.50.101", "192.168.50.10", "host-4"));
        assertEquals(LeaseState.DECLINED, repo.stateOf("192.168.50.101"), "Declined IP marked DECLINED");
    }

    private static void testStaticReservation() {
        InMemoryRepository repo = new InMemoryRepository();
        repo.reservations.put("52:54:00:12:34:56", "192.168.50.104");
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        // Unreserved client must skip 192.168.50.104 if earlier slots are taken
        DhcpPacket discover = clientPacket(DhcpMessageType.DISCOVER, "52:54:00:12:34:56", 0x55555555,
                "0.0.0.0", null, null, "reserved-vm");
        LeaseDecision offer = manager.handlePacket(discover);
        assertEquals("192.168.50.104", offer.getResponsePacket().getYiaddr(),
                "Reserved MAC gets reserved IP");

        // Another MAC requesting the reserved IP must get NAK
        LeaseDecision conflictNak = manager.handlePacket(clientPacket(DhcpMessageType.REQUEST,
                "02:00:00:00:00:AA", 0x55555556, "0.0.0.0", "192.168.50.104", "192.168.50.10", "other"));
        assertEquals(DhcpMessageType.NAK, conflictNak.getResponsePacket().getMessageType(),
                "Other MAC requesting reserved IP gets NAK");
    }

    private static void testConcurrentDiscoverAllocation() throws Exception {
        InMemoryRepository repo = new InMemoryRepository();
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            final int idx = i;
            tasks.add(() -> {
                String mac = String.format("02:11:22:33:44:%02X", idx);
                DhcpPacket discover = clientPacket(DhcpMessageType.DISCOVER, mac, 0x6000 + idx,
                        "0.0.0.0", null, null, "client-" + idx);
                return manager.handlePacket(discover).getResponsePacket().getYiaddr();
            });
        }

        List<Future<String>> futures = pool.invokeAll(tasks);
        pool.shutdown();

        Set<String> offeredIps = new HashSet<>();
        for (Future<String> f : futures) {
            offeredIps.add(f.get());
        }
        assertEquals(5, offeredIps.size(), "5 concurrent DISCOVERs receive 5 distinct IPs");
    }

    private static void testVpcsUnicastOfferEchoesOptions() {
        InMemoryRepository repo = new InMemoryRepository();
        LeaseManager manager = new LeaseManager(defaultConfig(), repo);

        byte[] clientIdBytes = new byte[]{0x01, 0x00, 0x50, 0x79, 0x66, 0x68, 0x00};
        DhcpPacket discover = clientPacket(DhcpMessageType.DISCOVER, "00:50:79:66:68:00", 0xE2282838,
                "0.0.0.0", null, null, "PC11");
        discover.setFlags(0x0000);
        discover.putOption(DhcpOptionCode.CLIENT_IDENTIFIER, clientIdBytes);

        LeaseDecision decision = manager.handlePacket(discover);
        assertTrue(decision.hasResponse(), "VPCS OFFER generated");
        DhcpPacket offer = decision.getResponsePacket();
        assertEquals(0x0000, offer.getFlags(), "Unicast flag preserved when forceBroadcast=false");
        assertEquals("0.0.0.0", offer.getSiaddr(), "siaddr left 0.0.0.0");
        assertEquals("192.168.50.100", offer.getYiaddr(), "Offered IP set");
        assertEquals("PC11", DhcpPacketCodec.getHostname(offer), "Option 12 echoed");
        assertEquals("01005079666800", DhcpPacketCodec.getClientIdentifierHex(offer), "Option 61 echoed");
        assertEquals(List.of(53, 1, 3, 6, 12, 51, 54, 61),
                new ArrayList<>(offer.getOptions().keySet()), "VPCS-compatible option order");
    }

    private static ServerConfig defaultConfig() {
        Properties p = new Properties();
        p.setProperty("server.identifier", "192.168.50.10");
        p.setProperty("server.default.subnet", "lab-subnet-50");
        p.setProperty("db.url", "jdbc:mysql://localhost/unused");
        p.setProperty("db.username", "unused");
        p.setProperty("db.password", "unused");
        return ServerConfig.fromProperties(p);
    }

    private static DhcpPacket clientPacket(DhcpMessageType type,
                                           String mac,
                                           int xid,
                                           String ciaddr,
                                           String requestedIp,
                                           String serverId,
                                           String hostname) {
        DhcpPacket p = new DhcpPacket();
        p.setOp(DhcpPacket.OP_BOOTREQUEST);
        p.setXid(xid);
        p.setFlags(DhcpPacket.FLAG_BROADCAST);
        p.setCiaddr(ciaddr);
        p.setChaddr(NetworkUtils.macToBytes(mac));
        DhcpPacketCodec.putMessageType(p, type);
        if (requestedIp != null) {
            DhcpPacketCodec.putIpOption(p, DhcpOptionCode.REQUESTED_IP_ADDRESS, requestedIp);
        }
        if (serverId != null) {
            DhcpPacketCodec.putIpOption(p, DhcpOptionCode.SERVER_IDENTIFIER, serverId);
        }
        if (hostname != null) {
            DhcpPacketCodec.putStringOption(p, DhcpOptionCode.HOST_NAME, hostname);
        }
        return p;
    }

    private static void expectCodecError(byte[] data, int len, String label) {
        try {
            DhcpPacketCodec.decode(data, len);
            throw new AssertionError("Expected DhcpCodecException for: " + label);
        } catch (DhcpCodecException expected) {
            passed++;
        }
    }

    private static void assertTrue(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("Assertion failed: " + label);
        }
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String label) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("Assertion failed [" + label + "]: expected=" + expected + ", actual=" + actual);
        }
        passed++;
    }

    /**
     * Thread-safe in-memory stub mimicking InnoDB row-level locking for unit tests.
     */
    private static final class InMemoryRepository implements DhcpRepository {

        private final SubnetConfig subnet = new SubnetConfig(
                1L,
                "lab-subnet-50",
                "192.168.50.0",
                "255.255.255.0",
                24,
                "192.168.50.1",
                List.of("8.8.8.8", "1.1.1.1"),
                "gns3.local",
                "192.168.50.255",
                3600,
                60,
                true
        );

        private final Map<String, LeaseRecord> leases = new LinkedHashMap<>();
        private final Map<String, String> reservations = new HashMap<>();
        private final List<String> events = new ArrayList<>();

        InMemoryRepository() {
            for (int i = 100; i <= 105; i++) {
                String ip = "192.168.50." + i;
                leases.put(ip, new LeaseRecord(i, 1L, ip, NetworkUtils.ipv4ToUnsignedInt(ip),
                        LeaseState.AVAILABLE, null, null, null, null, null, null, null, false));
            }
        }

        synchronized LeaseState stateOf(String ip) {
            return leases.get(ip).getState();
        }

        @Override
        public synchronized Optional<SubnetConfig> findSubnetForRequest(String giaddr, String defaultSubnetName) {
            return Optional.of(subnet);
        }

        @Override
        public synchronized Optional<LeaseRecord> allocateOffer(SubnetConfig s,
                                                                String mac,
                                                                String requestedIp,
                                                                String hostname,
                                                                String clientId,
                                                                String xid) {
            LeaseRecord candidate = null;
            String reserved = reservations.get(mac);
            if (reserved != null) {
                candidate = leases.get(reserved);
            }
            if (candidate == null) {
                for (LeaseRecord r : leases.values()) {
                    if (mac.equals(r.getMacAddress()) && r.getState() != LeaseState.DECLINED) {
                        candidate = r;
                        break;
                    }
                }
            }
            if (candidate == null) {
                for (LeaseRecord r : leases.values()) {
                    String owner = findReservationOwner(r.getIpAddress());
                    if (owner != null && !owner.equals(mac)) {
                        continue;
                    }
                    if (r.getState() == LeaseState.AVAILABLE) {
                        candidate = r;
                        break;
                    }
                }
            }
            if (candidate == null) {
                return Optional.empty();
            }
            Instant now = Instant.now();
            LeaseRecord updated = new LeaseRecord(candidate.getId(), s.getId(), candidate.getIpAddress(),
                    candidate.getIpInt(), LeaseState.OFFERED, mac, hostname, clientId, xid,
                    now, null, now.plusSeconds(s.getOfferTimeoutSeconds()), reserved != null);
            leases.put(candidate.getIpAddress(), updated);
            return Optional.of(updated);
        }

        @Override
        public synchronized Optional<LeaseRecord> confirmLease(SubnetConfig s,
                                                               String mac,
                                                               String targetIp,
                                                               String hostname,
                                                               String clientId,
                                                               String xid) {
            if (!NetworkUtils.isInSubnet(targetIp, s.getNetworkAddress(), s.getSubnetMask())) {
                return Optional.empty();
            }
            String owner = findReservationOwner(targetIp);
            if (owner != null && !owner.equals(mac)) {
                return Optional.empty();
            }
            LeaseRecord existing = leases.get(targetIp);
            if (existing == null || existing.getState() == LeaseState.DECLINED) {
                return Optional.empty();
            }
            if ((existing.getState() == LeaseState.OFFERED || existing.getState() == LeaseState.LEASED)
                    && existing.getMacAddress() != null && !existing.getMacAddress().equals(mac)) {
                return Optional.empty();
            }
            Instant now = Instant.now();
            LeaseRecord updated = new LeaseRecord(existing.getId(), s.getId(), targetIp, existing.getIpInt(),
                    LeaseState.LEASED, mac, hostname, clientId, xid,
                    existing.getOfferedAt(), now, now.plusSeconds(s.getLeaseDurationSeconds()),
                    owner != null);
            leases.put(targetIp, updated);
            return Optional.of(updated);
        }

        @Override
        public synchronized boolean releaseLease(SubnetConfig s, String mac, String ip, String xid) {
            LeaseRecord existing = leases.get(ip);
            if (existing == null || !mac.equals(existing.getMacAddress())) {
                return false;
            }
            leases.put(ip, new LeaseRecord(existing.getId(), s.getId(), ip, existing.getIpInt(),
                    LeaseState.AVAILABLE, null, null, null, null, null, null, null, false));
            return true;
        }

        @Override
        public synchronized boolean markDeclined(SubnetConfig s, String mac, String ip, String xid) {
            LeaseRecord existing = leases.get(ip);
            if (existing == null) {
                return false;
            }
            leases.put(ip, new LeaseRecord(existing.getId(), s.getId(), ip, existing.getIpInt(),
                    LeaseState.DECLINED, mac, null, null, xid, null, null, null, false));
            return true;
        }

        @Override
        public synchronized int reapExpiredLeases() {
            return 0;
        }

        @Override
        public synchronized void logEvent(Long subnetId, String eventType, String xid, String mac,
                                          String ip, String giaddr, String hostname, String message) {
            events.add(eventType);
        }

        @Override
        public synchronized Map<LeaseState, Integer> getLeaseStateCounts(String subnetName) {
            Map<LeaseState, Integer> map = new EnumMap<>(LeaseState.class);
            for (LeaseState st : LeaseState.values()) {
                map.put(st, 0);
            }
            for (LeaseRecord r : leases.values()) {
                map.put(r.getState(), map.get(r.getState()) + 1);
            }
            return map;
        }

        @Override
        public synchronized int initializePoolRange(String subnetName, String startIp, String endIp) {
            return 0;
        }

        private String findReservationOwner(String ip) {
            for (Map.Entry<String, String> entry : reservations.entrySet()) {
                if (entry.getValue().equals(ip)) {
                    return entry.getKey();
                }
            }
            return null;
        }
    }
}
