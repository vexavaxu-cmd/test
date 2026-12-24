package com.dhcp.codec;

/**
 * Thrown when a raw UDP payload cannot be decoded as a valid DHCPv4 packet
 * or when a packet cannot be encoded cleanly.
 */
public class DhcpCodecException extends Exception {

    private static final long serialVersionUID = 1L;

    public DhcpCodecException(String message) {
        super(message);
    }

    public DhcpCodecException(String message, Throwable cause) {
        super(message, cause);
    }
}
