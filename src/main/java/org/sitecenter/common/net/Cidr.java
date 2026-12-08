package org.sitecenter.common.net;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * Minimal immutable CIDR block (IPv4 or IPv6). Parsing never performs DNS lookups.
 * <p>
 * A plain address without "/prefix" is treated as a single-host block (/32 or /128).
 */
public final class Cidr {
    private final byte[] network;
    private final int prefixLength;

    private Cidr(byte[] network, int prefixLength) {
        this.network = network;
        this.prefixLength = prefixLength;
    }

    /**
     * Parses "a.b.c.d/n", "x:x::/n" or a bare IP literal.
     *
     * @throws IllegalArgumentException when the text is not a valid IP literal / prefix
     */
    public static Cidr parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("CIDR is null");
        }
        String t = text.trim();
        if (t.isEmpty()) {
            throw new IllegalArgumentException("CIDR is empty");
        }
        String addrPart = t;
        String prefixPart = null;
        int slash = t.indexOf('/');
        if (slash >= 0) {
            addrPart = t.substring(0, slash).trim();
            prefixPart = t.substring(slash + 1).trim();
        }
        byte[] bytes = parseLiteral(addrPart);
        if (bytes == null) {
            throw new IllegalArgumentException("Invalid IP address in CIDR: " + text);
        }
        int max = bytes.length * 8;
        int prefix = max;
        if (prefixPart != null) {
            if (prefixPart.isEmpty() || prefixPart.length() > 3 || !prefixPart.chars().allMatch(c -> c >= '0' && c <= '9')) {
                throw new IllegalArgumentException("Invalid prefix length in CIDR: " + text);
            }
            prefix = Integer.parseInt(prefixPart);
            if (prefix > max) {
                throw new IllegalArgumentException("Prefix length out of range in CIDR: " + text);
            }
        }
        return new Cidr(mask(bytes, prefix), prefix);
    }

    /** True when the address lies inside this block. IPv4 addresses are compared to IPv6 blocks in ::ffff:a.b.c.d form. */
    public boolean contains(InetAddress address) {
        if (address == null) {
            return false;
        }
        return containsBytes(address.getAddress());
    }

    boolean containsBytes(byte[] addr) {
        byte[] a = addr;
        if (a.length != network.length) {
            if (a.length == 4 && network.length == 16) {
                byte[] mapped = new byte[16];
                mapped[10] = (byte) 0xff;
                mapped[11] = (byte) 0xff;
                System.arraycopy(a, 0, mapped, 12, 4);
                a = mapped;
            } else {
                return false;
            }
        }
        int fullBytes = prefixLength / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (a[i] != network[i]) {
                return false;
            }
        }
        int rem = prefixLength % 8;
        if (rem == 0) {
            return true;
        }
        int m = (0xFF << (8 - rem)) & 0xFF;
        return (a[fullBytes] & m) == (network[fullBytes] & m);
    }

    private static byte[] mask(byte[] bytes, int prefix) {
        byte[] out = Arrays.copyOf(bytes, bytes.length);
        for (int i = 0; i < out.length; i++) {
            int bitsInByte = Math.max(0, Math.min(8, prefix - i * 8));
            int m = bitsInByte == 0 ? 0 : (0xFF << (8 - bitsInByte)) & 0xFF;
            out[i] = (byte) (out[i] & m);
        }
        return out;
    }

    /** Strict IP literal parser (no DNS). Returns 4 or 16 bytes, or null. */
    static byte[] parseLiteral(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        if (s.indexOf(':') >= 0) {
            String v6 = s;
            if (v6.startsWith("[") && v6.endsWith("]")) {
                v6 = v6.substring(1, v6.length() - 1);
            }
            try {
                // contains ':' so the JDK parses it as a literal and never queries DNS
                byte[] b = InetAddress.getByName(v6).getAddress();
                if (b.length == 4) {
                    // e.g. "::ffff:1.2.3.4" is returned as Inet4Address by the JDK; keep the IPv6 form
                    byte[] mapped = new byte[16];
                    mapped[10] = (byte) 0xff;
                    mapped[11] = (byte) 0xff;
                    System.arraycopy(b, 0, mapped, 12, 4);
                    return mapped;
                }
                return b;
            } catch (UnknownHostException e) {
                return null;
            }
        }
        return parseDottedQuad(s);
    }

    /** Strict dotted-quad parser: exactly four decimal octets 0..255, no DNS, no short forms. Returns null if invalid. */
    public static byte[] parseDottedQuad(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) {
                return null;
            }
            int v = 0;
            for (int k = 0; k < p.length(); k++) {
                char c = p.charAt(k);
                if (c < '0' || c > '9') {
                    return null;
                }
                v = v * 10 + (c - '0');
            }
            if (v > 255) {
                return null;
            }
            out[i] = (byte) v;
        }
        return out;
    }

    @Override
    public String toString() {
        try {
            return InetAddress.getByAddress(network).getHostAddress() + "/" + prefixLength;
        } catch (UnknownHostException e) {
            return "?/" + prefixLength;
        }
    }
}
