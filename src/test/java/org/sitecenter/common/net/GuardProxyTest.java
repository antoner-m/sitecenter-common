package org.sitecenter.common.net;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sitecenter.common.util.HttpDownloadResponse;
import org.sitecenter.common.util.HttpDownloaderMimic;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class GuardProxyTest {
    private HttpServer serverA; // 127.0.0.2 : redirect and ok
    private HttpServer serverB; // 127.0.0.3 : secret

    @BeforeEach
    void start() throws IOException {
        serverB = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.3"), 0), 0);
        serverB.createContext("/", ex -> respond(ex, 200, "secret-B"));
        serverB.start();
        int portB = serverB.getAddress().getPort();

        serverA = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0), 0);
        serverA.createContext("/redirect", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.3:" + portB + "/");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        serverA.createContext("/ok", ex -> respond(ex, 200, "ok-A"));
        serverA.start();

        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.singletonList("127.0.0.2/32"));
    }

    @AfterEach
    void stop() {
        serverA.stop(0);
        serverB.stop(0);
        PrivateNetworkPolicy.resetForTesting();
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    @Test
    void allowedTargetSucceeds() throws IOException {
        HttpDownloadResponse r = HttpDownloaderMimic.download(
                "http://127.0.0.2:" + serverA.getAddress().getPort() + "/ok", 5, 5);
        assertEquals(200, r.getStatusCode());
        assertEquals("ok-A", new String(r.getContent(), StandardCharsets.UTF_8));
    }

    @Test
    void redirectToBlockedHostIsNotFollowed() {
        String url = "http://127.0.0.2:" + serverA.getAddress().getPort() + "/redirect";
        try {
            HttpDownloadResponse r = HttpDownloaderMimic.download(url, 5, 5);
            // if no exception, the secret must still not have been fetched
            assertFalse(new String(r.getContent(), StandardCharsets.UTF_8).contains("secret-B"));
            assertTrue(r.getStatusCode() != 200, "redirect target must not be served");
        } catch (IOException expected) {
            // redirect hop refused by the guard
        }
    }

    @Test
    void directBlockedHostFails() {
        String url = "http://127.0.0.3:" + serverB.getAddress().getPort() + "/";
        try {
            HttpDownloadResponse r = HttpDownloaderMimic.download(url, 5, 5);
            assertFalse(new String(r.getContent(), StandardCharsets.UTF_8).contains("secret-B"));
            fail("expected the blocked host to be refused, got status " + r.getStatusCode());
        } catch (IOException expected) {
            // refused by the guard
        }
    }

    @Test
    void socksDomainConnectToLocalhostIsRefusedWith02() throws IOException {
        PrivateNetworkPolicy.setAllowCidrsForTesting(Collections.emptyList());
        assertEquals(0x02, socksConnectReply(domainRequest("localhost", 80)));
    }

    @Test
    void socksIpv4ConnectToBlockedIsRefusedWith02() throws IOException {
        byte[] req = {5, 1, 0, 1, 10, 0, 0, 1, 0, 80};
        assertEquals(0x02, socksConnectReply(req));
    }

    @Test
    void socksUnsupportedCommandGets07() throws IOException {
        byte[] req = domainRequest("example.com", 80);
        req[1] = 2; // BIND
        assertEquals(0x07, socksConnectReply(req));
    }

    @Test
    void socksWithoutNoAuthGetsFF() throws IOException {
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), GuardProxy.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(new byte[]{5, 1, 2});
            DataInputStream in = new DataInputStream(s.getInputStream());
            assertEquals(5, in.readUnsignedByte());
            assertEquals(0xFF, in.readUnsignedByte());
        }
    }

    @Test
    void badClientsDoNotKillTheProxy() throws IOException {
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), GuardProxy.port())) {
            s.getOutputStream().write(new byte[]{4, 1, 0, 80}); // SOCKS4 garbage
        }
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), GuardProxy.port())) {
            s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        }
        assertEquals(0x02, socksConnectReply(domainRequest("localhost", 80)));
    }

    @Test
    void chromeArgsAreExact() {
        List<String> args = GuardProxy.chromeArgs();
        assertEquals(List.of(
                "--proxy-server=socks5://127.0.0.1:" + GuardProxy.port(),
                "--proxy-bypass-list=<-loopback>",
                "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1",
                "--disable-quic",
                "--force-webrtc-ip-handling-policy=disable_non_proxied_udp"), args);
    }

    private static byte[] domainRequest(String host, int port) {
        byte[] h = host.getBytes(StandardCharsets.US_ASCII);
        byte[] req = new byte[7 + h.length];
        req[0] = 5;
        req[1] = 1;
        req[2] = 0;
        req[3] = 3;
        req[4] = (byte) h.length;
        System.arraycopy(h, 0, req, 5, h.length);
        req[5 + h.length] = (byte) (port >> 8);
        req[6 + h.length] = (byte) port;
        return req;
    }

    /** Performs greeting + request and returns the REP byte of the reply. */
    private static int socksConnectReply(byte[] request) throws IOException {
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), GuardProxy.port())) {
            s.setSoTimeout(10_000);
            OutputStream out = s.getOutputStream();
            DataInputStream in = new DataInputStream(s.getInputStream());
            out.write(new byte[]{5, 1, 0});
            out.flush();
            assertEquals(5, in.readUnsignedByte());
            assertEquals(0, in.readUnsignedByte());
            out.write(request);
            out.flush();
            byte[] reply = new byte[10];
            in.readFully(reply);
            assertEquals(5, reply[0]);
            return reply[1] & 0xFF;
        }
    }
}
