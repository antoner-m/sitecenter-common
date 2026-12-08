package org.sitecenter.common.net;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardedConnectTest {

    @BeforeEach
    void noAllowlist() {
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.emptyList());
    }

    @AfterEach
    void reset() {
        PrivateNetworkPolicy.resetForTesting();
    }

    @Test
    void privateTargetsAreBlocked() {
        for (String host : new String[]{"localhost", "127.0.0.1", "[::1]", "10.0.0.1", "::ffff:127.0.0.1", "169.254.169.254"}) {
            BlockedAddressException e = assertThrows(BlockedAddressException.class,
                    () -> GuardedConnect.connect(host, 80, 1000), host);
            assertNotNull(e.getAddress(), host);
            assertTrue(e.getMessage().startsWith("Target "), e.getMessage());
            assertTrue(e.getMessage().contains("resolves to a private or local network address ("), e.getMessage());
            assertTrue(e.getMessage().endsWith("); request blocked"), e.getMessage());
        }
        assertEquals("BLOCKED_PRIVATE_ADDRESS", BlockedAddressException.ERROR_CODE);
    }

    @Test
    void emptyHostIsNotLoopback() {
        assertThrows(UnknownHostException.class, () -> GuardedConnect.resolveAllowed(""));
        assertThrows(UnknownHostException.class, () -> GuardedConnect.resolveAllowed(null));
    }

    @Test
    void publicLiteralResolvesWithoutDns() throws IOException {
        List<InetAddress> addrs = GuardedConnect.resolveAllowed("8.8.8.8");
        assertEquals(1, addrs.size());
        assertEquals("8.8.8.8", addrs.get(0).getHostAddress());
    }

    @Test
    void allowlistedLoopbackConnects() throws Exception {
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.singletonList("127.0.0.0/8"));
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            try (Socket s = GuardedConnect.connect("127.0.0.1", server.getLocalPort(), 2000)) {
                assertTrue(s.isConnected());
                assertEquals(server.getLocalPort(), s.getPort());
            }
        }
    }

    @Test
    void connectionRefusedPropagates() throws Exception {
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.singletonList("127.0.0.0/8"));
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        assertThrows(IOException.class, () -> GuardedConnect.connect("127.0.0.1", port, 2000));
    }
}
