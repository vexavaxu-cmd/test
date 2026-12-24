package com.dhcp.model;

import java.util.Collections;
import java.util.List;

/**
 * Subnet configuration and DHCP options loaded from the MySQL {@code subnets} table.
 */
public final class SubnetConfig {

    private final long id;
    private final String name;
    private final String networkAddress;
    private final String subnetMask;
    private final int prefixLength;
    private final String routerIp;
    private final List<String> dnsServers;
    private final String domainName;
    private final String broadcastAddress;
    private final int leaseDurationSeconds;
    private final int offerTimeoutSeconds;
    private final boolean active;

    public SubnetConfig(long id,
                        String name,
                        String networkAddress,
                        String subnetMask,
                        int prefixLength,
                        String routerIp,
                        List<String> dnsServers,
                        String domainName,
                        String broadcastAddress,
                        int leaseDurationSeconds,
                        int offerTimeoutSeconds,
                        boolean active) {
        this.id = id;
        this.name = name;
        this.networkAddress = networkAddress;
        this.subnetMask = subnetMask;
        this.prefixLength = prefixLength;
        this.routerIp = routerIp;
        this.dnsServers = dnsServers == null ? Collections.emptyList() : Collections.unmodifiableList(dnsServers);
        this.domainName = domainName;
        this.broadcastAddress = broadcastAddress;
        this.leaseDurationSeconds = leaseDurationSeconds;
        this.offerTimeoutSeconds = offerTimeoutSeconds;
        this.active = active;
    }

    public long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getNetworkAddress() {
        return networkAddress;
    }

    public String getSubnetMask() {
        return subnetMask;
    }

    public int getPrefixLength() {
        return prefixLength;
    }

    public String getRouterIp() {
        return routerIp;
    }

    public List<String> getDnsServers() {
        return dnsServers;
    }

    public String getDomainName() {
        return domainName;
    }

    public String getBroadcastAddress() {
        return broadcastAddress;
    }

    public int getLeaseDurationSeconds() {
        return leaseDurationSeconds;
    }

    public int getOfferTimeoutSeconds() {
        return offerTimeoutSeconds;
    }

    public boolean isActive() {
        return active;
    }
}
