package com.dhcp.codec;

/**
 * Commonly used RFC 2132 DHCP option codes.
 */
public final class DhcpOptionCode {

    public static final int PAD = 0;
    public static final int SUBNET_MASK = 1;
    public static final int ROUTER = 3;
    public static final int DNS_SERVER = 6;
    public static final int HOST_NAME = 12;
    public static final int DOMAIN_NAME = 15;
    public static final int BROADCAST_ADDRESS = 28;
    public static final int REQUESTED_IP_ADDRESS = 50;
    public static final int IP_ADDRESS_LEASE_TIME = 51;
    public static final int MESSAGE_TYPE = 53;
    public static final int SERVER_IDENTIFIER = 54;
    public static final int PARAMETER_REQUEST_LIST = 55;
    public static final int MESSAGE = 56;
    public static final int RENEWAL_TIME_T1 = 58;
    public static final int REBINDING_TIME_T2 = 59;
    public static final int CLIENT_IDENTIFIER = 61;
    public static final int END = 255;

    private DhcpOptionCode() {
    }
}
