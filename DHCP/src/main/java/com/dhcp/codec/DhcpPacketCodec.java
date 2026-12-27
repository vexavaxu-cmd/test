package com.dhcp.codec;

import com.dhcp.model.DhcpMessageType;
import com.dhcp.model.DhcpPacket;
import com.dhcp.util.NetworkUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Java byte-level codec for RFC 2131 / RFC 2132 DHCPv4 messages.
 *
 * Packet layout:
 *   Bytes   0..235 : Fixed BOOTP header (op, htype, hlen, hops, xid, secs, flags,
 *                    ciaddr, yiaddr, siaddr, giaddr, chaddr[16], sname[64], file[128])
 *   Bytes 236..239 : DHCP Magic Cookie (0x63, 0x82, 0x53, 0x63)
 *   Bytes 240..N   : TLV-encoded options terminated by End option (0xFF)
 */
public final class DhcpPacketCodec {

    public static final int HEADER_SIZE = 236;
    public static final int MAGIC_COOKIE_SIZE = 4;
    public static final int MIN_PACKET_SIZE = HEADER_SIZE + MAGIC_COOKIE_SIZE;
    public static final int MAX_UDP_PACKET_SIZE = 1500;
    public static final int MIN_RESPONSE_SIZE = 300; // BOOTP legacy minimum compatibility

    private static final byte[] MAGIC_COOKIE = {
            (byte) 0x63, (byte) 0x82, (byte) 0x53, (byte) 0x63
    };

    private DhcpPacketCodec() {
    }

    public static DhcpPacket decode(byte[] data, int length) throws DhcpCodecException {
        if (data == null || length < MIN_PACKET_SIZE || length > data.length) {
            throw new DhcpCodecException("DHCP packet too short or invalid length: " + length);
        }

        // Verify RFC 2131 magic cookie at offset 236
        for (int i = 0; i < MAGIC_COOKIE_SIZE; i++) {
            if (data[HEADER_SIZE + i] != MAGIC_COOKIE[i]) {
                throw new DhcpCodecException("Invalid DHCP magic cookie at byte " + (HEADER_SIZE + i));
            }
        }

        DhcpPacket packet = new DhcpPacket();
        packet.setOp(data[0]);
        packet.setHtype(data[1]);
        packet.setHlen(data[2]);
        packet.setHops(data[3]);
        packet.setXid(readInt32(data, 4));
        packet.setSecs(readUInt16(data, 8));
        packet.setFlags(readUInt16(data, 10));
        packet.setCiaddr(NetworkUtils.bytesToIpv4(data, 12));
        packet.setYiaddr(NetworkUtils.bytesToIpv4(data, 16));
        packet.setSiaddr(NetworkUtils.bytesToIpv4(data, 20));
        packet.setGiaddr(NetworkUtils.bytesToIpv4(data, 24));

        byte[] chaddr = new byte[16];
        System.arraycopy(data, 28, chaddr, 0, 16);
        packet.setChaddr(chaddr);

        byte[] sname = new byte[64];
        System.arraycopy(data, 44, sname, 0, 64);
        packet.setSname(sname);

        byte[] file = new byte[128];
        System.arraycopy(data, 108, file, 0, 128);
        packet.setFile(file);

        // Parse TLV options starting at offset 240
        int offset = MIN_PACKET_SIZE;
        while (offset < length) {
            int code = data[offset++] & 0xFF;
            if (code == DhcpOptionCode.PAD) {
                continue;
            }
            if (code == DhcpOptionCode.END) {
                break;
            }
            if (offset >= length) {
                throw new DhcpCodecException("Truncated option length for option code " + code);
            }
            int optLen = data[offset++] & 0xFF;
            if (offset + optLen > length) {
                throw new DhcpCodecException("Truncated option payload for option code " + code
                        + " (declared " + optLen + " bytes)");
            }
            byte[] value = new byte[optLen];
            System.arraycopy(data, offset, value, 0, optLen);
            packet.putOption(code, value);
            offset += optLen;
        }

        return packet;
    }

    public static byte[] encode(DhcpPacket packet) throws DhcpCodecException {
        if (packet == null) {
            throw new DhcpCodecException("Cannot encode null DhcpPacket");
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(MIN_RESPONSE_SIZE, 360));
        out.write(packet.getOp());
        out.write(packet.getHtype());
        out.write(packet.getHlen());
        out.write(packet.getHops());
        writeInt32(out, packet.getXid());
        writeUInt16(out, packet.getSecs());
        writeUInt16(out, packet.getFlags());
        writeBytes(out, NetworkUtils.ipv4ToBytes(packet.getCiaddr()));
        writeBytes(out, NetworkUtils.ipv4ToBytes(packet.getYiaddr()));
        writeBytes(out, NetworkUtils.ipv4ToBytes(packet.getSiaddr()));
        writeBytes(out, NetworkUtils.ipv4ToBytes(packet.getGiaddr()));
        writeBytes(out, packet.getChaddr()); // always 16 bytes
        writeBytes(out, packet.getSname());  // always 64 bytes
        writeBytes(out, packet.getFile());   // always 128 bytes
        writeBytes(out, MAGIC_COOKIE);

        for (Map.Entry<Integer, byte[]> entry : packet.getOptions().entrySet()) {
            int code = entry.getKey() & 0xFF;
            if (code == DhcpOptionCode.PAD || code == DhcpOptionCode.END) {
                continue;
            }
            byte[] value = entry.getValue();
            if (value.length > 255) {
                throw new DhcpCodecException("DHCP option " + code + " exceeds 255-byte limit: " + value.length);
            }
            out.write(code);
            out.write(value.length);
            writeBytes(out, value);
        }

        out.write(DhcpOptionCode.END);

        // Pad to 300 bytes for compatibility with legacy BOOTP/DHCP clients
        while (out.size() < MIN_RESPONSE_SIZE) {
            out.write(DhcpOptionCode.PAD);
        }

        return out.toByteArray();
    }

    public static String getRequestedIp(DhcpPacket packet) {
        byte[] val = packet.getOption(DhcpOptionCode.REQUESTED_IP_ADDRESS);
        if (val == null || val.length != 4) {
            return null;
        }
        return NetworkUtils.bytesToIpv4(val);
    }

    public static String getServerIdentifier(DhcpPacket packet) {
        byte[] val = packet.getOption(DhcpOptionCode.SERVER_IDENTIFIER);
        if (val == null || val.length != 4) {
            return null;
        }
        return NetworkUtils.bytesToIpv4(val);
    }

    public static String getHostname(DhcpPacket packet) {
        byte[] val = packet.getOption(DhcpOptionCode.HOST_NAME);
        if (val == null || val.length == 0) {
            return null;
        }
        return new String(val, StandardCharsets.US_ASCII).replaceAll("[\\x00-\\x1F\\x7F]", "").trim();
    }

    public static String getClientIdentifierHex(DhcpPacket packet) {
        byte[] val = packet.getOption(DhcpOptionCode.CLIENT_IDENTIFIER);
        if (val == null || val.length == 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder(val.length * 2);
        for (byte b : val) {
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    public static void putMessageType(DhcpPacket packet, DhcpMessageType type) {
        packet.putOption(DhcpOptionCode.MESSAGE_TYPE, new byte[]{(byte) type.getCode()});
    }

    public static void putIpOption(DhcpPacket packet, int optionCode, String ip) {
        if (ip != null && !ip.isBlank()) {
            packet.putOption(optionCode, NetworkUtils.ipv4ToBytes(ip));
        }
    }

    public static void putIpListOption(DhcpPacket packet, int optionCode, List<String> ips) {
        if (ips == null || ips.isEmpty()) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(ips.size() * 4);
        for (String ip : ips) {
            writeBytes(out, NetworkUtils.ipv4ToBytes(ip));
        }
        packet.putOption(optionCode, out.toByteArray());
    }

    public static void putInt32Option(DhcpPacket packet, int optionCode, int value) {
        packet.putOption(optionCode, new byte[]{
                (byte) ((value >>> 24) & 0xFF),
                (byte) ((value >>> 16) & 0xFF),
                (byte) ((value >>> 8) & 0xFF),
                (byte) (value & 0xFF)
        });
    }

    public static void putStringOption(DhcpPacket packet, int optionCode, String value) {
        if (value != null && !value.isBlank()) {
            packet.putOption(optionCode, value.getBytes(StandardCharsets.US_ASCII));
        }
    }

    private static int readInt32(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

    private static int readUInt16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static void writeInt32(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeUInt16(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }
}
