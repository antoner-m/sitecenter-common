package org.sitecenter.common.net;

import lombok.extern.slf4j.Slf4j;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Decides whether an IP address belongs to a private, local, reserved or otherwise non-public network.
 * Decisions are taken on the raw address bytes, never on host names.
 * <p>
 * Development escape hatch: CIDRs from the system property {@value #ALLOW_PROPERTY} or the environment variable
 * {@value #ALLOW_ENV} (comma separated) are allowed even if they fall into a blocked range. The list is read lazily
 * on first use and a WARN is logged once when it is non-empty.
 */
@Slf4j
public final class PrivateNetworkPolicy {
    public static final String ALLOW_PROPERTY = "sitecenter.netguard.allowCidrs";
    public static final String ALLOW_ENV = "SITECENTER_NETGUARD_ALLOW_CIDRS";

    private static final List<Cidr> BLOCKED_V4 = parseAll(
            "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
            "192.0.0.0/24", "192.0.2.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24",
            "224.0.0.0/4", "240.0.0.0/4");

    private static final List<Cidr> BLOCKED_V6 = parseAll(
            "::/128", "::1/128", "fc00::/7", "fe80::/10", "fec0::/10", "ff00::/8", "2001:db8::/32", "2001::/32");

    private static final Object LOCK = new Object();
    private static volatile List<Cidr> allowList; // null = not loaded yet
    private static boolean warned;

    private PrivateNetworkPolicy() {
    }

    /** True when connecting to this address must be refused. */
    public static boolean isBlocked(InetAddress a) {
        if (a == null) {
            return true;
        }
        byte[] b = a.getAddress();
        byte[] embedded = embeddedIPv4(b);
        List<Cidr> allow = allowList();
        if (!allow.isEmpty()) {
            for (Cidr c : allow) {
                if (c.containsBytes(b) || (embedded != null && c.containsBytes(embedded))) {
                    return false;
                }
            }
        }
        if (b.length == 4) {
            return blockedV4(b);
        }
        if (b.length != 16) {
            return true; // unknown address family: fail closed
        }
        if (embedded != null) {
            return blockedV4(embedded);
        }
        for (Cidr c : BLOCKED_V6) {
            if (c.containsBytes(b)) {
                return true;
            }
        }
        return false;
    }

    /** Overrides the allowlist (replaces property/env). Intended for tests only. */
    public static void setAllowCidrsForTesting(List<String> cidrs) {
        List<Cidr> parsed = new ArrayList<>();
        if (cidrs != null) {
            for (String s : cidrs) {
                parsed.add(Cidr.parse(s));
            }
        }
        synchronized (LOCK) {
            allowList = Collections.unmodifiableList(parsed);
            warned = false;
            warnIfActive(parsed);
        }
    }

    /** Forgets any override and re-reads property/env on next use. Intended for tests only. */
    public static void resetForTesting() {
        synchronized (LOCK) {
            allowList = null;
            warned = false;
        }
    }

    private static List<Cidr> allowList() {
        List<Cidr> l = allowList;
        if (l != null) {
            return l;
        }
        synchronized (LOCK) {
            if (allowList == null) {
                List<Cidr> parsed = new ArrayList<>();
                String raw = System.getProperty(ALLOW_PROPERTY);
                if (raw == null || raw.trim().isEmpty()) {
                    raw = System.getenv(ALLOW_ENV);
                }
                if (raw != null) {
                    for (String part : raw.split(",")) {
                        if (part.trim().isEmpty()) {
                            continue;
                        }
                        try {
                            parsed.add(Cidr.parse(part));
                        } catch (IllegalArgumentException e) {
                            log.warn("Ignoring invalid CIDR '{}' in netguard allowlist: {}", part.trim(), e.getMessage());
                        }
                    }
                }
                allowList = Collections.unmodifiableList(parsed);
                warnIfActive(parsed);
            }
            return allowList;
        }
    }

    private static void warnIfActive(List<Cidr> parsed) {
        if (!parsed.isEmpty() && !warned) {
            warned = true;
            log.warn("SSRF protection allowlist is ACTIVE ({}); these networks bypass the private-network block list. "
                    + "Do not use in production.", parsed);
        }
    }

    private static boolean blockedV4(byte[] b) {
        for (Cidr c : BLOCKED_V4) {
            if (c.containsBytes(b)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the embedded IPv4 bytes for IPv4-mapped (::ffff:0:0/96), IPv4-compatible (::/96), NAT64 (64:ff9b::/96)
     * and 6to4 (2002::/16) addresses, otherwise null.
     */
    private static byte[] embeddedIPv4(byte[] b) {
        if (b.length != 16) {
            return null;
        }
        boolean zeros10 = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                zeros10 = false;
                break;
            }
        }
        if (zeros10) {
            boolean mapped = b[10] == (byte) 0xff && b[11] == (byte) 0xff;
            boolean compat = b[10] == 0 && b[11] == 0;
            if (mapped || compat) {
                return new byte[]{b[12], b[13], b[14], b[15]};
            }
        }
        if (b[0] == 0x00 && b[1] == 0x64 && b[2] == (byte) 0xff && b[3] == (byte) 0x9b) {
            boolean zeros = true;
            for (int i = 4; i < 12; i++) {
                if (b[i] != 0) {
                    zeros = false;
                    break;
                }
            }
            if (zeros) {
                return new byte[]{b[12], b[13], b[14], b[15]};
            }
        }
        if (b[0] == 0x20 && b[1] == 0x02) {
            return new byte[]{b[2], b[3], b[4], b[5]};
        }
        return null;
    }

    private static List<Cidr> parseAll(String... cidrs) {
        List<Cidr> out = new ArrayList<>();
        for (String c : cidrs) {
            out.add(Cidr.parse(c));
        }
        return Collections.unmodifiableList(out);
    }
}
