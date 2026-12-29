package com.sassobullo.git4mc.download;

import java.util.Objects;

/**
 * Configuration for the optional schematic HTTP server.
 *
 * <p>The default configuration is disabled and uses a loopback address. Port
 * {@code 0} is allowed and asks the operating system for an available port;
 * the actual port can be obtained from a download URI after the server starts.
 *
 * <p>The listener is loopback-only by design: the host must be a loopback
 * literal ({@code 127.0.0.0/8} IPv4 or {@code ::1}) or the literal name
 * {@code localhost}. Wildcard addresses ({@code 0.0.0.0}, {@code ::},
 * {@code *}) and every other host are rejected. Arbitrary hostnames are not
 * resolved here; only {@code localhost} is accepted as a name, which keeps
 * configuration validation deterministic and DNS-independent.
 * {@link SchematicHttpServer#start()} re-checks the resolved bind address as
 * a second line of defense.
 */
public record SchematicHttpConfig(boolean enabled, String host, int port) {
    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8080;
    public static final SchematicHttpConfig DISABLED =
            new SchematicHttpConfig(false, DEFAULT_HOST, DEFAULT_PORT);

    private static final String LOOPBACK_NAME = "localhost";
    private static final String IPV6_LOOPBACK = "::1";

    public SchematicHttpConfig {
        Objects.requireNonNull(host, "host");
        host = host.trim();
        if (host.isEmpty()) {
            throw new IllegalArgumentException("host must not be blank");
        }
        if (!isLoopbackHost(host)) {
            throw new IllegalArgumentException(
                    "HTTP host must be a loopback address (127.0.0.0/8, ::1) or \""
                            + LOOPBACK_NAME + "\", got: " + host
                            + ". The schematic HTTP listener is local-only; use "
                            + DEFAULT_HOST + " or a separately reachable HTTP setup "
                            + "for remote downloads.");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535: " + port);
        }
    }

    /**
     * Returns whether {@code host} is an acceptable loopback-only bind host:
     * the literal {@code localhost}, the IPv6 loopback literal {@code ::1},
     * or an IPv4 literal within {@code 127.0.0.0/8}. Wildcards and other
     * addresses or names are rejected. IPv4 parsing is strict (four decimal
     * octets, 0-255 each) so no DNS resolution is involved.
     */
    private static boolean isLoopbackHost(String host) {
        if (host.equalsIgnoreCase(LOOPBACK_NAME)) {
            return true;
        }
        if (host.indexOf(':') >= 0) {
            // IPv6 literal (or a name containing a colon, which is invalid).
            // Only the loopback literal is accepted; wildcards such as "::"
            // and IPv4-mapped forms such as "::0.0.0.0" are rejected.
            return host.equalsIgnoreCase(IPV6_LOOPBACK);
        }
        if (host.indexOf('.') < 0) {
            // A bare hostname other than "localhost": reject deterministically
            // instead of resolving it through DNS.
            return false;
        }
        String[] octets = host.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        int first = -1;
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3) {
                return false;
            }
            int value = 0;
            for (int i = 0; i < octet.length(); i++) {
                char digit = octet.charAt(i);
                if (digit < '0' || digit > '9') {
                    return false;
                }
                value = value * 10 + (digit - '0');
            }
            if (value > 255) {
                return false;
            }
            if (first < 0) {
                first = value;
            }
        }
        return first == 127;
    }

    /** Returns the safe, disabled default configuration. */
    public static SchematicHttpConfig disabled() {
        return DISABLED;
    }

    /** Returns an enabled configuration bound to loopback on the default port. */
    public static SchematicHttpConfig enabledOnDefaultPort() {
        return new SchematicHttpConfig(true, DEFAULT_HOST, DEFAULT_PORT);
    }

    /** Returns an enabled configuration bound to loopback on the supplied port. */
    public static SchematicHttpConfig enabled(int port) {
        return new SchematicHttpConfig(true, DEFAULT_HOST, port);
    }
}
