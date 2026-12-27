package com.dhcp.model;

import java.time.Instant;

/**
 * Represents a single IP address lease record persisted in MySQL.
 */
public final class LeaseRecord {

    private final long id;
    private final long subnetId;
    private final String ipAddress;
    private final long ipInt;
    private final LeaseState state;
    private final String macAddress;
    private final String hostname;
    private final String clientId;
    private final String xid;
    private final Instant offeredAt;
    private final Instant leaseStart;
    private final Instant leaseEnd;
    private final boolean staticReservation;

    public LeaseRecord(long id,
                       long subnetId,
                       String ipAddress,
                       long ipInt,
                       LeaseState state,
                       String macAddress,
                       String hostname,
                       String clientId,
                       String xid,
                       Instant offeredAt,
                       Instant leaseStart,
                       Instant leaseEnd,
                       boolean staticReservation) {
        this.id = id;
        this.subnetId = subnetId;
        this.ipAddress = ipAddress;
        this.ipInt = ipInt;
        this.state = state;
        this.macAddress = macAddress;
        this.hostname = hostname;
        this.clientId = clientId;
        this.xid = xid;
        this.offeredAt = offeredAt;
        this.leaseStart = leaseStart;
        this.leaseEnd = leaseEnd;
        this.staticReservation = staticReservation;
    }

    public long getId() {
        return id;
    }

    public long getSubnetId() {
        return subnetId;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public long getIpInt() {
        return ipInt;
    }

    public LeaseState getState() {
        return state;
    }

    public String getMacAddress() {
        return macAddress;
    }

    public String getHostname() {
        return hostname;
    }

    public String getClientId() {
        return clientId;
    }

    public String getXid() {
        return xid;
    }

    public Instant getOfferedAt() {
        return offeredAt;
    }

    public Instant getLeaseStart() {
        return leaseStart;
    }

    public Instant getLeaseEnd() {
        return leaseEnd;
    }

    public boolean isStaticReservation() {
        return staticReservation;
    }

    public boolean isExpiredAt(Instant now) {
        return leaseEnd != null && !leaseEnd.isAfter(now);
    }
}
