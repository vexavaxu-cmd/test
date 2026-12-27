package com.dhcp.model;

/**
 * Lifecycle states persisted in MySQL for each IPv4 lease slot.
 */
public enum LeaseState {
    AVAILABLE,
    OFFERED,
    LEASED,
    EXPIRED,
    DECLINED
}
