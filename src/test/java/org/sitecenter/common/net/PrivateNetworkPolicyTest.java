package org.sitecenter.common.net;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrivateNetworkPolicyTest {

    @BeforeEach
    void noAllowlist() {
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.emptyList());
    }

    @AfterEach
    void reset() {
        PrivateNetworkPolicy.resetForTesting();
    }

    private static boolean blocked(String ip) throws UnknownHostException {
        return PrivateNetworkPolicy.isBlocked(InetAddress.getByName(ip));
    }

    private static void assertBlocked(String... ips) throws UnknownHostException {
        for (String ip : ips) {
            assertTrue(blocked(ip), ip + " must be blocked");
        }
    }

    private static void assertAllowed(String... ips) throws UnknownHostException {
        for (String ip : ips) {
            assertFalse(blocked(ip), ip + " must be allowed");
        }
    }

    @Test
    void ipv4RangesInsideAndEdges() throws Exception {
        // first, middle, last of each blocked range
        assertBlocked("0.0.0.0", "0.1.2.3", "0.255.255.255");
        assertBlocked("10.0.0.0", "10.1.2.3", "10.255.255.255");
        assertBlocked("100.64.0.0", "100.100.100.100", "100.127.255.255");
        assertBlocked("127.0.0.0", "127.0.0.1", "127.255.255.255");
        assertBlocked("169.254.0.0", "169.254.169.254", "169.254.255.255");
        assertBlocked("172.16.0.0", "172.20.1.1", "172.31.255.255");
        assertBlocked("192.0.0.0", "192.0.0.8", "192.0.0.255");
        assertBlocked("192.0.2.0", "192.0.2.1", "192.0.2.255");
        assertBlocked("192.168.0.0", "192.168.1.1", "192.168.255.255");
        assertBlocked("198.18.0.0", "198.19.1.1", "198.19.255.255");
        assertBlocked("198.51.100.0", "198.51.100.7", "198.51.100.255");
        assertBlocked("203.0.113.0", "203.0.113.7", "203.0.113.255");
        assertBlocked("224.0.0.0", "230.1.1.1", "239.255.255.255");
        assertBlocked("240.0.0.0", "250.1.1.1", "255.255.255.254", "255.255.255.255");
    }

    @Test
    void ipv4NeighboursOutsideRangesAreAllowed() throws Exception {
        assertAllowed("1.0.0.0", "9.255.255.255", "11.0.0.0");
        assertAllowed("100.63.255.255", "100.128.0.0");
        assertAllowed("126.255.255.255", "128.0.0.0");
        assertAllowed("169.253.255.255", "169.255.0.0");
        assertAllowed("172.15.255.255", "172.32.0.0");
        assertAllowed("191.255.255.255", "192.0.1.0", "192.0.3.0");
        assertAllowed("192.167.255.255", "192.169.0.0");
        assertAllowed("198.17.255.255", "198.20.0.0");
        assertAllowed("198.51.99.255", "198.51.101.0");
        assertAllowed("203.0.112.255", "203.0.114.0");
        assertAllowed("223.255.255.255");
    }

    @Test
    void publicControls() throws Exception {
        assertAllowed("1.1.1.1", "8.8.8.8", "93.184.215.14", "2606:4700::1111", "2a00:1450::1");
    }

    @Test
    void ipv6Ranges() throws Exception {
        assertBlocked("::", "::1");
        assertBlocked("::2"); // IPv4-compatible ::/96 -> 0.0.0.2 (0.0.0.0/8)
        assertBlocked("fc00::", "fd12:3456::1", "fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
        assertAllowed("fbff:ffff:ffff:ffff:ffff:ffff:ffff:ffff", "fe00::");
        assertBlocked("fe80::", "fe80::1", "febf:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
        assertBlocked("fec0::", "fec0::1", "feff:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
        assertBlocked("ff00::", "ff02::1", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
        assertBlocked("2001:db8::", "2001:db8:1::1", "2001:db8:ffff:ffff:ffff:ffff:ffff:ffff");
        assertAllowed("2001:db7:ffff:ffff:ffff:ffff:ffff:ffff", "2001:db9::");
        assertBlocked("2001::", "2001:0:4136:e378:8000:63bf:3fff:fdd2", "2001:0:ffff:ffff:ffff:ffff:ffff:ffff");
        assertAllowed("2001:1::", "2002:808:808::1");
    }

    @Test
    void embeddedIPv4() throws Exception {
        assertBlocked("::ffff:127.0.0.1", "::ffff:10.1.2.3", "::ffff:7f00:1");
        assertAllowed("::ffff:8.8.8.8");
        // raw 16-byte mapped form regardless of how the JDK normalises it
        byte[] mapped = new byte[16];
        mapped[10] = (byte) 0xff;
        mapped[11] = (byte) 0xff;
        mapped[12] = 127;
        mapped[15] = 1;
        assertTrue(PrivateNetworkPolicy.isBlocked(java.net.Inet6Address.getByAddress(null, mapped, -1)));
        mapped[12] = 8;
        mapped[13] = 8;
        mapped[14] = 8;
        mapped[15] = 8;
        assertFalse(PrivateNetworkPolicy.isBlocked(java.net.Inet6Address.getByAddress(null, mapped, -1)));

        // IPv4-compatible ::/96
        assertBlocked("::127.0.0.1", "::10.0.0.1");
        assertAllowed("::8.8.8.8");
        // NAT64
        assertBlocked("64:ff9b::a00:1", "64:ff9b::7f00:1", "64:ff9b::c0a8:1");
        assertAllowed("64:ff9b::808:808");
        // 6to4: IPv4 in bytes 2..5
        assertBlocked("2002:7f00:1::1", "2002:a00:1::1", "2002:c0a8:101::");
        assertAllowed("2002:808:808::1");
    }

    @Test
    void unusualIPv4LiteralForms() throws Exception {
        // The JDK accepts "127.1" and decimal "2130706433" as literals (no DNS); if a JDK rejects them, skip.
        for (String form : new String[]{"127.1", "2130706433", "0x7f.1", "0177.0.0.1"}) {
            InetAddress a;
            try {
                a = InetAddress.getByName(form);
            } catch (UnknownHostException e) {
                continue; // form not supported by this JDK: nothing to check
            }
            if (a.isLoopbackAddress()) {
                assertTrue(PrivateNetworkPolicy.isBlocked(a), form + " must be blocked");
            }
        }
        InetAddress shortForm = InetAddress.getByName("127.1");
        assertTrue(PrivateNetworkPolicy.isBlocked(shortForm));
    }

    @Test
    void nullIsBlocked() {
        assertTrue(PrivateNetworkPolicy.isBlocked(null));
    }

    @Test
    void allowlistOverridesBlockList() throws Exception {
        assertBlocked("127.0.0.1", "127.0.0.2", "10.1.1.1");
        PrivateNetworkPolicy.setAllowCidrsForTesting(Arrays.asList("127.0.0.0/8", "10.1.1.1/32"));
        assertAllowed("127.0.0.1", "127.9.9.9", "10.1.1.1");
        assertBlocked("10.1.1.2", "192.168.1.1");
        // allowlist also matches the embedded IPv4 of IPv6 forms
        assertAllowed("::ffff:127.0.0.1", "64:ff9b::7f00:1");
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.singletonList("::1/128"));
        assertAllowed("::1");
        assertBlocked("127.0.0.1");
        PrivateNetworkPolicy.resetForTesting();
    }

    @Test
    void allowlistFromSystemProperty() throws Exception {
        String old = System.getProperty(PrivateNetworkPolicy.ALLOW_PROPERTY);
        try {
            PrivateNetworkPolicy.resetForTesting();
            System.setProperty(PrivateNetworkPolicy.ALLOW_PROPERTY, " 127.0.0.0/8 , garbage, 10.0.0.0/8");
            assertAllowed("127.0.0.1", "10.2.3.4");
            assertBlocked("192.168.0.1");
        } finally {
            if (old == null) {
                System.clearProperty(PrivateNetworkPolicy.ALLOW_PROPERTY);
            } else {
                System.setProperty(PrivateNetworkPolicy.ALLOW_PROPERTY, old);
            }
        }
    }

    @Test
    void cidrParsing() throws Exception {
        Cidr c = Cidr.parse("192.168.1.77/24");
        assertTrue(c.contains(InetAddress.getByName("192.168.1.1")));
        assertTrue(c.contains(InetAddress.getByName("192.168.1.255")));
        assertFalse(c.contains(InetAddress.getByName("192.168.2.0")));
        assertEquals("192.168.1.0/24", c.toString());
        assertTrue(Cidr.parse("1.2.3.4").contains(InetAddress.getByName("1.2.3.4")));
        assertFalse(Cidr.parse("1.2.3.4").contains(InetAddress.getByName("1.2.3.5")));
        assertTrue(Cidr.parse("0.0.0.0/0").contains(InetAddress.getByName("8.8.8.8")));
        assertFalse(Cidr.parse("0.0.0.0/0").contains(InetAddress.getByName("::1")));
        assertTrue(Cidr.parse("fe80::/10").contains(InetAddress.getByName("febf::1")));
        assertFalse(Cidr.parse("fe80::/10").contains(InetAddress.getByName("fec0::1")));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("localhost/8"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse("10.0.0.0/"));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse(""));
        assertThrows(IllegalArgumentException.class, () -> Cidr.parse(null));
    }
}
