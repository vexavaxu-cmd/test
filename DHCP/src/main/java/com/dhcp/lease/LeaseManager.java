package com.dhcp.lease;

import com.dhcp.codec.DhcpOptionCode;
import com.dhcp.codec.DhcpPacketCodec;
import com.dhcp.config.ServerConfig;
import com.dhcp.db.DhcpRepository;
import com.dhcp.model.DhcpMessageType;
import com.dhcp.model.DhcpPacket;
import com.dhcp.model.LeaseRecord;
import com.dhcp.model.SubnetConfig;
import com.dhcp.util.NetworkUtils;

import java.sql.SQLException;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Core RFC 2131 DHCP state machine handling DISCOVER, OFFER, REQUEST, ACK, NAK,
 * RELEASE, and DECLINE messages backed by {@link DhcpRepository}.
 */
public final class LeaseManager {

    private static final Logger LOG = Logger.getLogger(LeaseManager.class.getName());

    private final ServerConfig config;
    private final DhcpRepository repository;

    public LeaseManager(ServerConfig config, DhcpRepository repository) {
        this.config = config;
        this.repository = repository;
    }

    public LeaseDecision handlePacket(DhcpPacket request) {
        if (request.getOp() != DhcpPacket.OP_BOOTREQUEST) {
            return LeaseDecision.noReply("Ignored non-BOOTREQUEST op=" + request.getOp());
        }

        DhcpMessageType messageType = request.getMessageType();
        if (messageType == null) {
            return LeaseDecision.noReply("Ignored packet missing DHCP Message Type (Option 53)");
        }

        String mac = request.getClientMac();
        String xid = NetworkUtils.toHexXid(request.getXid());
        String giaddr = request.getGiaddr();
        String hostname = DhcpPacketCodec.getHostname(request);

        try {
            Optional<SubnetConfig> subnetOpt = repository.findSubnetForRequest(
                    giaddr, config.getDefaultSubnetName());
            if (subnetOpt.isEmpty()) {
                String msg = "No active subnet matched giaddr=" + giaddr
                        + " or default=" + config.getDefaultSubnetName();
                repository.logEvent(null, "ERROR", xid, mac, null, giaddr, hostname, msg);
                return LeaseDecision.noReply(msg);
            }

            SubnetConfig subnet = subnetOpt.get();
            return switch (messageType) {
                case DISCOVER -> handleDiscover(subnet, request, mac, xid, hostname);
                case REQUEST -> handleRequest(subnet, request, mac, xid, hostname);
                case RELEASE -> handleRelease(subnet, request, mac, xid, hostname);
                case DECLINE -> handleDecline(subnet, request, mac, xid, hostname);
                default -> LeaseDecision.noReply("Ignored unsupported DHCP message type: " + messageType);
            };
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "Database error while handling " + messageType + " from " + mac, e);
            repository.logEvent(null, "ERROR", xid, mac, null, giaddr, hostname,
                    "DB error on " + messageType + ": " + e.getMessage());
            return LeaseDecision.noReply("Database error handling " + messageType + " from " + mac);
        }
    }

    private LeaseDecision handleDiscover(SubnetConfig subnet,
                                         DhcpPacket request,
                                         String mac,
                                         String xid,
                                         String hostname) throws SQLException {
        String requestedIp = DhcpPacketCodec.getRequestedIp(request);
        String clientId = DhcpPacketCodec.getClientIdentifierHex(request);
        String giaddr = request.getGiaddr();

        repository.logEvent(subnet.getId(), "DISCOVER", xid, mac, requestedIp, giaddr, hostname,
                "Received DHCPDISCOVER" + (requestedIp != null ? " requesting " + requestedIp : ""));

        Optional<LeaseRecord> offerOpt = repository.allocateOffer(
                subnet, mac, requestedIp, hostname, clientId, xid);
        if (offerOpt.isEmpty()) {
            String msg = "No available IP addresses in subnet " + subnet.getName();
            repository.logEvent(subnet.getId(), "ERROR", xid, mac, requestedIp, giaddr, hostname, msg);
            return LeaseDecision.noReply(msg);
        }

        LeaseRecord offer = offerOpt.get();
        DhcpPacket response = buildStandardReply(request, subnet, offer.getIpAddress(), DhcpMessageType.OFFER);

        String summary = "DHCPOFFER " + offer.getIpAddress() + " -> " + mac + " (xid=" + xid
                + ", subnet=" + subnet.getName() + ")";
        repository.logEvent(subnet.getId(), "OFFER", xid, mac, offer.getIpAddress(), giaddr, hostname,
                "Offered " + offer.getIpAddress() + " (offer timeout " + subnet.getOfferTimeoutSeconds() + "s)");
        return LeaseDecision.reply(response, summary, false);
    }

    private LeaseDecision handleRequest(SubnetConfig subnet,
                                        DhcpPacket request,
                                        String mac,
                                        String xid,
                                        String hostname) throws SQLException {
        String serverIdOption = DhcpPacketCodec.getServerIdentifier(request);
        String giaddr = request.getGiaddr();

        // RFC 2131 Section 4.3.2: Ignore REQUEST addressed to a different DHCP server
        if (serverIdOption != null && !serverIdOption.equals(config.getServerIdentifier())) {
            return LeaseDecision.noReply("Ignored DHCPREQUEST targeting server " + serverIdOption
                    + " (this server is " + config.getServerIdentifier() + ")");
        }

        String requestedIp = DhcpPacketCodec.getRequestedIp(request);
        String targetIp = !NetworkUtils.isZeroIp(requestedIp) ? requestedIp : request.getCiaddr();
        String clientId = DhcpPacketCodec.getClientIdentifierHex(request);

        repository.logEvent(subnet.getId(), "REQUEST", xid, mac, targetIp, giaddr, hostname,
                "Received DHCPREQUEST for " + targetIp
                        + (serverIdOption != null ? " (serverId=" + serverIdOption + ")" : " (renew/reboot)"));

        if (NetworkUtils.isZeroIp(targetIp)) {
            DhcpPacket nak = buildNak(request, "Missing requested IP or ciaddr");
            repository.logEvent(subnet.getId(), "NAK", xid, mac, null, giaddr, hostname,
                    "Sent DHCPNAK: missing requested IP");
            return LeaseDecision.reply(nak, "DHCPNAK -> " + mac + " (missing IP)", true);
        }

        Optional<LeaseRecord> leaseOpt = repository.confirmLease(
                subnet, mac, targetIp, hostname, clientId, xid);

        if (leaseOpt.isEmpty()) {
            String reason = "Requested address " + targetIp + " is unavailable, reserved, or outside subnet "
                    + subnet.getNetworkAddress() + "/" + subnet.getPrefixLength();
            DhcpPacket nak = buildNak(request, reason);
            repository.logEvent(subnet.getId(), "NAK", xid, mac, targetIp, giaddr, hostname,
                    "Sent DHCPNAK: " + reason);
            return LeaseDecision.reply(nak, "DHCPNAK " + targetIp + " -> " + mac, true);
        }

        LeaseRecord leased = leaseOpt.get();
        DhcpPacket ack = buildStandardReply(request, subnet, leased.getIpAddress(), DhcpMessageType.ACK);
        if (!NetworkUtils.isZeroIp(request.getCiaddr())) {
            ack.setCiaddr(request.getCiaddr());
        }

        String summary = "DHCPACK " + leased.getIpAddress() + " -> " + mac + " (xid=" + xid
                + ", lease=" + subnet.getLeaseDurationSeconds() + "s)";
        repository.logEvent(subnet.getId(), "ACK", xid, mac, leased.getIpAddress(), giaddr, hostname,
                "Granted lease for " + subnet.getLeaseDurationSeconds() + "s");
        return LeaseDecision.reply(ack, summary, false);
    }

    private LeaseDecision handleRelease(SubnetConfig subnet,
                                        DhcpPacket request,
                                        String mac,
                                        String xid,
                                        String hostname) throws SQLException {
        String ipToRelease = !NetworkUtils.isZeroIp(request.getCiaddr())
                ? request.getCiaddr()
                : DhcpPacketCodec.getRequestedIp(request);
        String giaddr = request.getGiaddr();

        if (NetworkUtils.isZeroIp(ipToRelease)) {
            return LeaseDecision.noReply("Ignored DHCPRELEASE with 0.0.0.0 address from " + mac);
        }

        boolean released = repository.releaseLease(subnet, mac, ipToRelease, xid);
        String msg = released
                ? "Released IP " + ipToRelease + " back to AVAILABLE"
                : "Ignored DHCPRELEASE for " + ipToRelease + " (not leased to " + mac + ")";
        repository.logEvent(subnet.getId(), "RELEASE", xid, mac, ipToRelease, giaddr, hostname, msg);
        return LeaseDecision.noReply(msg);
    }

    private LeaseDecision handleDecline(SubnetConfig subnet,
                                        DhcpPacket request,
                                        String mac,
                                        String xid,
                                        String hostname) throws SQLException {
        String declinedIp = DhcpPacketCodec.getRequestedIp(request);
        if (NetworkUtils.isZeroIp(declinedIp)) {
            declinedIp = request.getCiaddr();
        }
        String giaddr = request.getGiaddr();

        if (NetworkUtils.isZeroIp(declinedIp)) {
            return LeaseDecision.noReply("Ignored DHCPDECLINE with no IP from " + mac);
        }

        boolean updated = repository.markDeclined(subnet, mac, declinedIp, xid);
        String msg = updated
                ? "Marked IP " + declinedIp + " as DECLINED due to client conflict report"
                : "Received DHCPDECLINE for unknown IP " + declinedIp;
        repository.logEvent(subnet.getId(), "DECLINE", xid, mac, declinedIp, giaddr, hostname, msg);
        return LeaseDecision.noReply(msg);
    }

    private DhcpPacket buildStandardReply(DhcpPacket request,
                                          SubnetConfig subnet,
                                          String assignedIp,
                                          DhcpMessageType replyType) {
        DhcpPacket reply = new DhcpPacket();
        reply.setOp(DhcpPacket.OP_BOOTREPLY);
        reply.setHtype(request.getHtype());
        reply.setHlen(request.getHlen());
        reply.setHops((byte) 0);
        reply.setXid(request.getXid());
        reply.setSecs(0);
        int replyFlags = request.getFlags();
        if (config.isForceBroadcastResponse() && NetworkUtils.isZeroIp(request.getGiaddr())) {
            replyFlags |= DhcpPacket.FLAG_BROADCAST;
        }
        reply.setFlags(replyFlags);
        reply.setCiaddr("0.0.0.0");
        reply.setYiaddr(assignedIp);
        // RFC 2131: siaddr is for BOOTP/PXE next-server; DHCP server identity belongs in Option 54.
        reply.setSiaddr("0.0.0.0");
        reply.setGiaddr(request.getGiaddr());
        reply.setChaddr(request.getChaddr());

        int leaseSeconds = subnet.getLeaseDurationSeconds();

        // Option layout matching successful client exchanges (RFC 2132 + RFC 6842):
        //   53 (Type), 1 (Mask), 3 (Router), 6 (DNS), 12 (Host Name echoed),
        //   51 (Lease Time), 54 (Server ID), 61 (Client ID echoed)
        DhcpPacketCodec.putMessageType(reply, replyType);
        DhcpPacketCodec.putIpOption(reply, DhcpOptionCode.SUBNET_MASK, subnet.getSubnetMask());
        DhcpPacketCodec.putIpOption(reply, DhcpOptionCode.ROUTER, subnet.getRouterIp());
        DhcpPacketCodec.putIpListOption(reply, DhcpOptionCode.DNS_SERVER, subnet.getDnsServers());
        byte[] hostnameOpt = request.getOption(DhcpOptionCode.HOST_NAME);
        if (hostnameOpt != null && hostnameOpt.length > 0) {
            reply.putOption(DhcpOptionCode.HOST_NAME, hostnameOpt);
        }
        DhcpPacketCodec.putInt32Option(reply, DhcpOptionCode.IP_ADDRESS_LEASE_TIME, leaseSeconds);
        DhcpPacketCodec.putIpOption(reply, DhcpOptionCode.SERVER_IDENTIFIER, config.getServerIdentifier());
        // RFC 6842: Echo Client Identifier (Option 61) verbatim when sent by the client
        byte[] clientIdOpt = request.getOption(DhcpOptionCode.CLIENT_IDENTIFIER);
        if (clientIdOpt != null && clientIdOpt.length > 0) {
            reply.putOption(DhcpOptionCode.CLIENT_IDENTIFIER, clientIdOpt);
        }
        return reply;
    }

    private DhcpPacket buildNak(DhcpPacket request, String message) {
        DhcpPacket nak = new DhcpPacket();
        nak.setOp(DhcpPacket.OP_BOOTREPLY);
        nak.setHtype(request.getHtype());
        nak.setHlen(request.getHlen());
        nak.setHops((byte) 0);
        nak.setXid(request.getXid());
        nak.setSecs(0);
        // RFC 2131 Section 4.1: DHCPNAK is always broadcast when not relayed
        nak.setFlags(request.getFlags() | DhcpPacket.FLAG_BROADCAST);
        nak.setCiaddr("0.0.0.0");
        nak.setYiaddr("0.0.0.0");
        nak.setSiaddr("0.0.0.0");
        nak.setGiaddr(request.getGiaddr());
        nak.setChaddr(request.getChaddr());

        DhcpPacketCodec.putMessageType(nak, DhcpMessageType.NAK);
        DhcpPacketCodec.putIpOption(nak, DhcpOptionCode.SERVER_IDENTIFIER, config.getServerIdentifier());
        DhcpPacketCodec.putStringOption(nak, DhcpOptionCode.MESSAGE, message);
        return nak;
    }
}
