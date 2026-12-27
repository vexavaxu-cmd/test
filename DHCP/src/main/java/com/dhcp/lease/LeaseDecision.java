package com.dhcp.lease;

import com.dhcp.model.DhcpPacket;

/**
 * Result of processing a single inbound DHCP message.
 */
public final class LeaseDecision {

    private final DhcpPacket responsePacket;
    private final String summary;
    private final boolean forceBroadcast;

    private LeaseDecision(DhcpPacket responsePacket, String summary, boolean forceBroadcast) {
        this.responsePacket = responsePacket;
        this.summary = summary;
        this.forceBroadcast = forceBroadcast;
    }

    public static LeaseDecision reply(DhcpPacket response, String summary, boolean forceBroadcast) {
        return new LeaseDecision(response, summary, forceBroadcast);
    }

    public static LeaseDecision noReply(String summary) {
        return new LeaseDecision(null, summary, false);
    }

    public DhcpPacket getResponsePacket() {
        return responsePacket;
    }

    public boolean hasResponse() {
        return responsePacket != null;
    }

    public String getSummary() {
        return summary;
    }

    public boolean isForceBroadcast() {
        return forceBroadcast;
    }
}
