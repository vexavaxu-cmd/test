package com.dhcp.util;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Stateless helpers for IPv4 address conversion, subnet matching, and MAC formatting.
 */
public final class NetworkUtils {

    private NetworkUtils() {
    }

    public static String bytesToMac(byte[] chaddr, int hlen) {
        int len = Math.min(Math.max(hlen, 0), chaddr.length);
        if (len == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(len * 3 - 1);
        for (int i = 0; i < len; i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(String.format(Locale.ROOT, "%02X", chaddr[i] & 0xFF));
        }
        return sb.toString();
    }

    public static byte[] macToBytes(String mac) {
        if (mac == null || mac.isBlank()) {
            throw new IllegalArgumentException("MAC address must not be blank");
        }
        String[] parts = mac.trim().split("[:-]");
        if (parts.length != 6) {
            throw new IllegalArgumentException("Invalid MAC address: " + mac);
        }
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) {
            int val = Integer.parseInt(parts[i], 16);
            if (val < 0 || val > 255) {
                throw new IllegalArgumentException("Invalid MAC octet in: " + mac);
            }
            out[i] = (byte) val;
        }
        return out;
    }

    public static String normalizeMac(String mac) {
        return bytesToMac(macToBytes(mac), 6);
    }

    public static byte[] ipv4ToBytes(String ip) {
        if (ip == null || ip.isBlank()) {
            throw new IllegalArgumentException("IPv4 address must not be blank");
        }
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) {
            throw new IllegalArgumentException("Invalid IPv4 address: " + ip);
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int octet = Integer.parseInt(parts[i]);
            if (octet < 0 || octet > 255) {
                throw new IllegalArgumentException("Invalid IPv4 octet in: " + ip);
            }
            bytes[i] = (byte) octet;
        }
        return bytes;
    }

    public static String bytesToIpv4(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) + "."
                + (bytes[offset + 1] & 0xFF) + "."
                + (bytes[offset + 2] & 0xFF) + "."
                + (bytes[offset + 3] & 0xFF);
    }

    public static String bytesToIpv4(byte[] bytes) {
        if (bytes == null || bytes.length != 4) {
            throw new IllegalArgumentException("Expected 4 bytes for IPv4 address");
        }
        return bytesToIpv4(bytes, 0);
    }

    public static long ipv4ToUnsignedInt(String ip) {
        byte[] b = ipv4ToBytes(ip);
        return ((long) (b[0] & 0xFF) << 24)
                | ((long) (b[1] & 0xFF) << 16)
                | ((long) (b[2] & 0xFF) << 8)
                | (b[3] & 0xFF);
    }

    public static String unsignedIntToIpv4(long value) {
        if (value < 0 || value > 0xFFFFFFFFL) {
            throw new IllegalArgumentException("Out of IPv4 unsigned 32-bit range: " + value);
        }
        return ((value >>> 24) & 0xFF) + "."
                + ((value >>> 16) & 0xFF) + "."
                + ((value >>> 8) & 0xFF) + "."
                + (value & 0xFF);
    }

    public static boolean isZeroIp(String ip) {
        return ip == null || ip.isBlank() || "0.0.0.0".equals(ip.trim());
    }

    public static boolean isInSubnet(String ip, String networkAddress, String subnetMask) {
        if (isZeroIp(ip)) {
            return false;
        }
        long ipVal = ipv4ToUnsignedInt(ip);
        long netVal = ipv4ToUnsignedInt(networkAddress);
        long maskVal = ipv4ToUnsignedInt(subnetMask);
        return (ipVal & maskVal) == (netVal & maskVal);
    }

    public static int maskToPrefixLength(String subnetMask) {
        long mask = ipv4ToUnsignedInt(subnetMask);
        return Long.bitCount(mask);
    }

    public static InetAddress toInet4Address(String ip) {
        try {
            InetAddress addr = InetAddress.getByAddress(ipv4ToBytes(ip));
            if (!(addr instanceof Inet4Address)) {
                throw new IllegalArgumentException("Not an IPv4 address: " + ip);
            }
            return addr;
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Invalid IPv4 address: " + ip, e);
        }
    }

    public static List<String> parseIpList(String csv) {
        List<String> result = new ArrayList<>();
        if (csv == null || csv.isBlank()) {
            return result;
        }
        for (String token : csv.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                // Validate format
                ipv4ToBytes(trimmed);
                result.add(trimmed);
            }
        }
        return result;
    }

    public static String toHexXid(int xid) {
        return String.format(Locale.ROOT, "0x%08X", xid);
    }
}
