package org.sitecenter.common.net;

import java.io.IOException;
import java.net.InetAddress;

/** Thrown when a target resolves to a private or local network address and the request is refused. */
public class BlockedAddressException extends IOException {
    public static final String ERROR_CODE = "BLOCKED_PRIVATE_ADDRESS";

    private final String host;
    private final transient InetAddress address;

    public BlockedAddressException(String host, InetAddress address) {
        super("Target " + host + " resolves to a private or local network address ("
                + (address == null ? "unknown" : address.getHostAddress()) + "); request blocked");
        this.host = host;
        this.address = address;
    }

    public String getHost() {
        return host;
    }

    /** The offending address, may be null. */
    public InetAddress getAddress() {
        return address;
    }
}
