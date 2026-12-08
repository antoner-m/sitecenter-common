package org.sitecenter.common.net;

import lombok.extern.slf4j.Slf4j;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process SOCKS5 proxy (RFC 1928, no authentication, CONNECT only) bound to 127.0.0.1 on an ephemeral port.
 * Every outbound connection is made through {@link GuardedConnect}, so private/local targets are refused after DNS
 * resolution and the connection is pinned to the checked address. Because each redirect hop of an HTTP client is a
 * new connection through this proxy, every hop is checked.
 * <p>
 * Use {@link #proxy()} with {@link java.net.URL#openConnection(Proxy)}, or {@link #chromeArgs()} for headless Chrome.
 */
@Slf4j
public final class GuardProxy {
    private static final int HANDSHAKE_TIMEOUT_MS = 30_000;
    private static final int IDLE_TIMEOUT_MS = 120_000;
    private static final int BUFFER_SIZE = 8192;

    private static final int MAX_CLIENTS = 2000;
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();
    /** Cached daemon-thread pool, bounded; when saturated the client socket is closed. */
    private static final ThreadPoolExecutor CLIENTS = new ThreadPoolExecutor(0, MAX_CLIENTS, 60L, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> {
        Thread t = new Thread(r, "guard-proxy-" + THREAD_SEQ.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private static final Object LOCK = new Object();
    private static volatile GuardProxy instance;
    private static volatile int connectTimeoutMs = 15_000;

    private final ServerSocket server;

    private GuardProxy(ServerSocket server) {
        this.server = server;
    }

    /** SOCKS proxy pointing at the local guard; starts it on first use. */
    public static Proxy proxy() {
        return new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", port()));
    }

    /** Local port of the guard (starts it on first use). */
    public static int port() {
        return get().server.getLocalPort();
    }

    /** Command line arguments that force Chrome/Chromium to route everything through the guard. */
    public static List<String> chromeArgs() {
        return Arrays.asList(
                "--proxy-server=socks5://127.0.0.1:" + port(),
                "--proxy-bypass-list=<-loopback>",
                "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1",
                "--disable-quic",
                "--force-webrtc-ip-handling-policy=disable_non_proxied_udp");
    }

    /** Timeout for the guarded outbound connect (default 15000 ms). */
    public static void setConnectTimeoutMs(int ms) {
        if (ms <= 0) {
            throw new IllegalArgumentException("connect timeout must be positive");
        }
        connectTimeoutMs = ms;
    }

    private static GuardProxy get() {
        GuardProxy p = instance;
        if (p != null) {
            return p;
        }
        synchronized (LOCK) {
            if (instance == null) {
                try {
                    ServerSocket ss = new ServerSocket(0, 128, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
                    GuardProxy gp = new GuardProxy(ss);
                    Thread t = new Thread(gp::acceptLoop, "guard-proxy-accept");
                    t.setDaemon(true);
                    t.start();
                    instance = gp;
                    log.info("GuardProxy (SOCKS5) listening on 127.0.0.1:{}", ss.getLocalPort());
                } catch (IOException e) {
                    throw new IllegalStateException("Cannot start GuardProxy", e);
                }
            }
            return instance;
        }
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                try {
                    CLIENTS.execute(() -> handle(client));
                } catch (RejectedExecutionException e) {
                    log.warn("GuardProxy too many concurrent connections; client rejected");
                    closeQuietly(client);
                }
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
                log.warn("GuardProxy accept failed: {}", e.toString());
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } catch (RuntimeException e) {
                log.warn("GuardProxy accept loop error", e);
            }
        }
    }

    private void handle(Socket client) {
        Socket target = null;
        try {
            client.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            client.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();

            // greeting
            if (in.readUnsignedByte() != 5) {
                return;
            }
            int nMethods = in.readUnsignedByte();
            boolean noAuth = false;
            for (int i = 0; i < nMethods; i++) {
                if (in.readUnsignedByte() == 0) {
                    noAuth = true;
                }
            }
            if (!noAuth) {
                out.write(new byte[]{5, (byte) 0xFF});
                out.flush();
                return;
            }
            out.write(new byte[]{5, 0});
            out.flush();

            // request
            if (in.readUnsignedByte() != 5) {
                return;
            }
            int cmd = in.readUnsignedByte();
            in.readUnsignedByte(); // reserved
            int atyp = in.readUnsignedByte();
            String host;
            switch (atyp) {
                case 1: {
                    byte[] a = new byte[4];
                    in.readFully(a);
                    host = InetAddress.getByAddress(a).getHostAddress();
                    break;
                }
                case 3: {
                    int len = in.readUnsignedByte();
                    byte[] n = new byte[len];
                    in.readFully(n);
                    host = new String(n, StandardCharsets.UTF_8);
                    break;
                }
                case 4: {
                    byte[] a = new byte[16];
                    in.readFully(a);
                    host = InetAddress.getByAddress(a).getHostAddress();
                    break;
                }
                default:
                    reply(out, 0x08);
                    return;
            }
            int port = in.readUnsignedShort();
            if (cmd != 1) {
                reply(out, 0x07);
                return;
            }

            try {
                target = GuardedConnect.connect(host, port, connectTimeoutMs);
            } catch (BlockedAddressException e) {
                log.warn("GuardProxy blocked connect to host={} ip={}", host,
                        e.getAddress() == null ? "?" : e.getAddress().getHostAddress());
                reply(out, 0x02);
                return;
            } catch (UnknownHostException e) {
                reply(out, 0x04);
                return;
            } catch (ConnectException e) {
                String m = e.getMessage();
                reply(out, m != null && m.toLowerCase().contains("refused") ? 0x05 : 0x01);
                return;
            } catch (IOException e) {
                reply(out, 0x01);
                return;
            }
            reply(out, 0x00);

            client.setSoTimeout(IDLE_TIMEOUT_MS);
            target.setSoTimeout(IDLE_TIMEOUT_MS);
            target.setTcpNoDelay(true);
            pipe(client, target);
        } catch (IOException | RuntimeException e) {
            // bad or vanished client: nothing to report
        } finally {
            closeQuietly(target);
            closeQuietly(client);
        }
    }

    private static void reply(OutputStream out, int code) throws IOException {
        out.write(new byte[]{5, (byte) code, 0, 1, 0, 0, 0, 0, 0, 0});
        out.flush();
    }

    /** Pumps bytes both ways; returns (and the caller closes both sockets) when either direction ends. */
    private static void pipe(Socket a, Socket b) {
        Thread other = new Thread(() -> {
            copy(b, a);
            closeQuietly(a);
            closeQuietly(b);
        }, "guard-proxy-pipe");
        other.setDaemon(true);
        other.start();
        copy(a, b);
        closeQuietly(a);
        closeQuietly(b);
        try {
            other.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void copy(Socket from, Socket to) {
        byte[] buf = new byte[BUFFER_SIZE];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (SocketException e) {
            // closed by the other direction
        } catch (IOException e) {
            // timeout or reset
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) {
            return;
        }
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
