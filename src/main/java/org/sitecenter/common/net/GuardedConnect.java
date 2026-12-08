package org.sitecenter.common.net;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Connect-time SSRF guard: resolves the host once, refuses private/local addresses, and connects to the exact
 * address that was checked (DNS pinning), so a second lookup can never return a different answer.
 */
public final class GuardedConnect {
    private GuardedConnect() {
    }

    /**
     * Resolves {@code host} (IP literals are parsed without DNS) and returns all addresses if none is blocked.
     *
     * @throws BlockedAddressException if ANY resolved address is private/local
     * @throws UnknownHostException    if the name does not resolve
     */
    public static List<InetAddress> resolveAllowed(String host) throws IOException {
        String h = stripBrackets(host);
        if (h == null || h.trim().isEmpty()) {
            // InetAddress.getAllByName("") would silently return loopback
            throw new UnknownHostException("empty host");
        }
        InetAddress[] all = InetAddress.getAllByName(h);
        for (InetAddress a : all) {
            if (PrivateNetworkPolicy.isBlocked(a)) {
                throw new BlockedAddressException(h, a);
            }
        }
        return Collections.unmodifiableList(Arrays.asList(all));
    }

    /** Opens a TCP connection to the checked (pinned) address; tries addresses in order, throws the last failure. */
    public static Socket connect(String host, int port, int timeoutMs) throws IOException {
        List<InetAddress> addrs = resolveAllowed(host);
        IOException last = null;
        for (InetAddress addr : addrs) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(addr, port), timeoutMs);
                return s;
            } catch (IOException e) {
                last = e;
                closeQuietly(s);
            }
        }
        throw last != null ? last : new UnknownHostException(host);
    }

    /**
     * Opens a guarded TCP connection and layers TLS on top of it (SNI is set unless host is an IP literal).
     * The handshake is NOT performed: the caller must call {@link SSLSocket#startHandshake()}. Certificate hostname
     * verification is whatever the caller configures on the factory / SSLParameters.
     */
    public static SSLSocket connectTls(String host, int port, int timeoutMs, SSLSocketFactory f) throws IOException {
        Socket raw = connect(host, port, timeoutMs);
        try {
            String h = stripBrackets(host);
            SSLSocket ssl = (SSLSocket) f.createSocket(raw, h, port, true);
            if (!isIpLiteral(h)) {
                try {
                    SSLParameters p = ssl.getSSLParameters();
                    p.setServerNames(Collections.singletonList(new SNIHostName(h)));
                    ssl.setSSLParameters(p);
                } catch (IllegalArgumentException e) {
                    // name not valid for SNI (e.g. underscore); continue without it
                }
            }
            return ssl;
        } catch (IOException | RuntimeException e) {
            closeQuietly(raw);
            throw e;
        }
    }

    static String stripBrackets(String host) {
        if (host != null && host.length() > 1 && host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean isIpLiteral(String h) {
        return h.indexOf(':') >= 0 || Cidr.parseDottedQuad(h) != null;
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
