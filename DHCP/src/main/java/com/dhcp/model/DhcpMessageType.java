package com.dhcp.model;

/**
 * DHCP Message Types defined in RFC 2132 Section 9.6 (Option 53).
 */
public enum DhcpMessageType {
    DISCOVER(1),
    OFFER(2),
    REQUEST(3),
    DECLINE(4),
    ACK(5),
    NAK(6),
    RELEASE(7),
    INFORM(8);

    private final int code;

    DhcpMessageType(int code) {
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static DhcpMessageType fromCode(int code) {
        for (DhcpMessageType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return null;
    }
}
