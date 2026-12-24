package com.dhcp.model;

import com.dhcp.util.NetworkUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured representation of an RFC 2131 DHCPv4 message.
 */
public final class DhcpPacket {

    public static final byte OP_BOOTREQUEST = 1;
    public static final byte OP_BOOTREPLY = 2;
    public static final byte HTYPE_ETHERNET = 1;
    public static final byte HLEN_ETHERNET = 6;
    public static final int FLAG_BROADCAST = 0x8000;

    private byte op;
    private byte htype = HTYPE_ETHERNET;
    private byte hlen = HLEN_ETHERNET;
    private byte hops;
    private int xid;
    private int secs;
    private int flags;
    private String ciaddr = "0.0.0.0";
    private String yiaddr = "0.0.0.0";
    private String siaddr = "0.0.0.0";
    private String giaddr = "0.0.0.0";
    private byte[] chaddr = new byte[16];
    private byte[] sname = new byte[64];
    private byte[] file = new byte[128];

    private final Map<Integer, byte[]> options = new LinkedHashMap<>();

    public byte getOp() {
        return op;
    }

    public void setOp(byte op) {
        this.op = op;
    }

    public byte getHtype() {
        return htype;
    }

    public void setHtype(byte htype) {
        this.htype = htype;
    }

    public byte getHlen() {
        return hlen;
    }

    public void setHlen(byte hlen) {
        this.hlen = hlen;
    }

    public byte getHops() {
        return hops;
    }

    public void setHops(byte hops) {
        this.hops = hops;
    }

    public int getXid() {
        return xid;
    }

    public void setXid(int xid) {
        this.xid = xid;
    }

    public int getSecs() {
        return secs;
    }

    public void setSecs(int secs) {
        this.secs = secs & 0xFFFF;
    }

    public int getFlags() {
        return flags;
    }

    public void setFlags(int flags) {
        this.flags = flags & 0xFFFF;
    }

    public boolean isBroadcastFlagSet() {
        return (flags & FLAG_BROADCAST) != 0;
    }

    public String getCiaddr() {
        return ciaddr;
    }

    public void setCiaddr(String ciaddr) {
        this.ciaddr = ciaddr;
    }

    public String getYiaddr() {
        return yiaddr;
    }

    public void setYiaddr(String yiaddr) {
        this.yiaddr = yiaddr;
    }

    public String getSiaddr() {
        return siaddr;
    }

    public void setSiaddr(String siaddr) {
        this.siaddr = siaddr;
    }

    public String getGiaddr() {
        return giaddr;
    }

    public void setGiaddr(String giaddr) {
        this.giaddr = giaddr;
    }

    public byte[] getChaddr() {
        return Arrays.copyOf(chaddr, chaddr.length);
    }

    public void setChaddr(byte[] chaddr) {
        byte[] copy = new byte[16];
        if (chaddr != null) {
            System.arraycopy(chaddr, 0, copy, 0, Math.min(chaddr.length, 16));
        }
        this.chaddr = copy;
    }

    public String getClientMac() {
        return NetworkUtils.bytesToMac(chaddr, hlen & 0xFF);
    }

    public byte[] getSname() {
        return Arrays.copyOf(sname, sname.length);
    }

    public void setSname(byte[] sname) {
        byte[] copy = new byte[64];
        if (sname != null) {
            System.arraycopy(sname, 0, copy, 0, Math.min(sname.length, 64));
        }
        this.sname = copy;
    }

    public byte[] getFile() {
        return Arrays.copyOf(file, file.length);
    }

    public void setFile(byte[] file) {
        byte[] copy = new byte[128];
        if (file != null) {
            System.arraycopy(file, 0, copy, 0, Math.min(file.length, 128));
        }
        this.file = copy;
    }

    public void putOption(int code, byte[] value) {
        options.put(code & 0xFF, value == null ? new byte[0] : Arrays.copyOf(value, value.length));
    }

    public byte[] getOption(int code) {
        byte[] val = options.get(code & 0xFF);
        return val == null ? null : Arrays.copyOf(val, val.length);
    }

    public Map<Integer, byte[]> getOptions() {
        Map<Integer, byte[]> copy = new LinkedHashMap<>();
        for (Map.Entry<Integer, byte[]> entry : options.entrySet()) {
            copy.put(entry.getKey(), Arrays.copyOf(entry.getValue(), entry.getValue().length));
        }
        return Collections.unmodifiableMap(copy);
    }

    public DhcpMessageType getMessageType() {
        byte[] val = options.get(53);
        if (val == null || val.length != 1) {
            return null;
        }
        return DhcpMessageType.fromCode(val[0] & 0xFF);
    }
}
