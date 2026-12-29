package com.sassobullo.git4mc.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small, read-only HTTP server for files in a designated schematic export
 * directory.
 *
 * <p>Construction does not open a socket. Call {@link #start()} when enabled
 * and call {@link #close()} (or {@link #stop()}) during mod shutdown. A
 * disabled configuration makes {@code start()} a no-op. The server supports
 * GET requests only and does not provide directory listings.
 *
 * <p>Paths are resolved below the real export directory, and symbolic links
 * are checked after resolution so that they cannot expose files outside that
 * directory. Handler threads are daemons and are stopped with the server.
 *
 * <p>The listener is loopback-only: {@link SchematicHttpConfig} rejects
 * non-loopback hosts, and {@link #start()} re-checks the resolved bind
 * address before opening the socket.
 */
public final class SchematicHttpServer implements AutoCloseable {
    private static final AtomicInteger THREAD_IDS = new AtomicInteger();

    private final Path exportDirectory;
    private final SchematicHttpConfig config;
    private final Object lifecycleLock = new Object();

    private HttpServer server;
    private ExecutorService executor;

    /**
     * Creates a server using the disabled default configuration.
     *
     * @param exportDirectory directory containing files that may be downloaded
     */
    public SchematicHttpServer(Path exportDirectory) {
        this(exportDirectory, SchematicHttpConfig.disabled());
    }

    /**
     * Creates a server. The export directory is created when an enabled server
     * is started.
     *
     * @param exportDirectory directory containing files that may be downloaded
     * @param config          HTTP enablement, bind host, and bind port
     */
    public SchematicHttpServer(Path exportDirectory, SchematicHttpConfig config) {
        this.exportDirectory = Objects.requireNonNull(exportDirectory, "exportDirectory")
                .toAbsolutePath().normalize();
        this.config = Objects.requireNonNull(config, "config");
    }

    /**
     * Starts the HTTP listener if it is enabled and not already running.
     * Calling this method more than once while running has no effect. A stopped
     * instance may be started again.
     *
     * @throws IOException if the export directory or HTTP listener cannot be
     *                     created
     */
    public void start() throws IOException {
        synchronized (lifecycleLock) {
            if (!config.enabled() || server != null) {
                return;
            }

            Files.createDirectories(exportDirectory);
            Path root = exportDirectory.toRealPath();
            InetSocketAddress bindAddress = new InetSocketAddress(config.host(), config.port());
            if (bindAddress.isUnresolved()) {
                throw new IOException("Cannot resolve HTTP host: " + config.host());
            }
            // Defensive second line of defense: SchematicHttpConfig already
            // rejects non-loopback hosts, but a future configuration path or
            // a name such as "localhost" that resolves elsewhere must not be
            // able to open a non-loopback listener.
            if (!bindAddress.getAddress().isLoopbackAddress()) {
                throw new IOException("Schematic HTTP server must bind to a loopback address, "
                        + "but host \"" + config.host() + "\" resolved to "
                        + bindAddress.getAddress().getHostAddress());
            }

            HttpServer newServer = HttpServer.create(bindAddress, 0);
            ExecutorService newExecutor = null;
            try {
                newExecutor = Executors.newCachedThreadPool(runnable -> {
                    Thread thread = new Thread(
                            runnable, "git4mc-schematic-http-" + THREAD_IDS.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
                newServer.setExecutor(newExecutor);
                // Capture the real root in the handler rather than reading
                // mutable lifecycle state from request threads.
                newServer.createContext("/", exchange -> handle(exchange, root));
                newServer.start();
                server = newServer;
                executor = newExecutor;
            } catch (RuntimeException e) {
                try {
                    newServer.stop(0);
                } finally {
                    if (newExecutor != null) {
                        newExecutor.shutdownNow();
                    }
                }
                throw e;
            }
        }
    }

    /** Stops the listener and its handlers. This method is idempotent. */
    public void stop() {
        synchronized (lifecycleLock) {
            HttpServer runningServer = server;
            ExecutorService runningExecutor = executor;
            server = null;
            executor = null;
            try {
                if (runningServer != null) {
                    runningServer.stop(0);
                }
            } finally {
                if (runningExecutor != null) {
                    runningExecutor.shutdownNow();
                }
            }
        }
    }

    /** Stops the server; intended for try-with-resources and mod shutdown. */
    @Override
    public void close() {
        stop();
    }

    /** Returns whether this instance currently has a running listener. */
    public boolean isRunning() {
        synchronized (lifecycleLock) {
            return server != null;
        }
    }

    /**
     * Constructs a download URI for a file relative to the export directory.
     * The path is validated and URL-escaped, but is not required to exist yet.
     *
     * @param relativePath relative file path using {@code /} separators
     * @return an HTTP URI using the actual bound port
     * @throws IllegalStateException if the server is disabled or not running
     * @throws IllegalArgumentException if the relative path is unsafe
     */
    public URI downloadUri(String relativePath) {
        synchronized (lifecycleLock) {
            if (server == null) {
                throw new IllegalStateException("Schematic HTTP server is disabled or not running");
            }
            String validPath = validateRelativePath(relativePath);
            InetSocketAddress address = server.getAddress();
            try {
                URI uri = new URI(
                        "http", null, urlHost(address), address.getPort(),
                        "/" + validPath, null, null);
                return URI.create(uri.toASCIIString());
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Cannot construct download URI", e);
            }
        }
    }

    /**
     * Constructs a download URL for a file relative to the export directory.
     *
     * @see #downloadUri(String)
     */
    public URL downloadUrl(String relativePath) throws MalformedURLException {
        return downloadUri(relativePath).toURL();
    }

    private static void handle(HttpExchange exchange, Path root) {
        try {
            route(exchange, root);
        } catch (InvalidPathException e) {
            sendError(exchange, 400, "Bad request");
        } catch (AccessDeniedException | SecurityException e) {
            sendError(exchange, 403, "Forbidden");
        } catch (NoSuchFileException | FileSystemLoopException e) {
            sendError(exchange, 404, "Not found");
        } catch (IOException e) {
            // If streaming has already started, this response cannot replace
            // the partial response; closing the exchange terminates it.
            sendError(exchange, 500, "Internal server error");
        } finally {
            exchange.close();
        }
    }

    private static void route(HttpExchange exchange, Path root) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", "GET");
            sendError(exchange, 405, "Method not allowed");
            return;
        }

        Path file = resolveFile(root, exchange.getRequestURI().getPath());
        if (file == null) {
            sendError(exchange, 404, "Not found");
            return;
        }
        serveFile(exchange, file);
    }

    /**
     * Resolves a request path below {@code root}. A {@code null} result means
     * that the requested path is not a regular file.
     */
    private static Path resolveFile(Path root, String uriPath) throws IOException {
        if (uriPath == null || !uriPath.startsWith("/")
                || uriPath.indexOf('\0') >= 0 || uriPath.indexOf('\\') >= 0) {
            throw new InvalidPathException(String.valueOf(uriPath), "Invalid export path");
        }

        String relative = uriPath.substring(1);
        if (relative.isEmpty()) {
            return null;
        }
        if (relative.startsWith("/")) {
            throw new SecurityException("Absolute request paths are not allowed");
        }
        for (String segment : relative.split("/", -1)) {
            if (segment.equals("..")) {
                throw new SecurityException("Parent path segments are not allowed");
            }
        }

        Path candidate = root.resolve(relative).normalize();
        if (candidate.equals(root) || !candidate.startsWith(root)) {
            throw new SecurityException("Export path escapes the export directory");
        }

        // toRealPath also resolves symbolic links. Checking the result prevents
        // a link in the export tree from exposing an unrelated file.
        Path realFile = candidate.toRealPath();
        if (!realFile.startsWith(root)) {
            throw new SecurityException("Export path escapes the export directory");
        }
        return Files.isRegularFile(realFile) ? realFile : null;
    }

    private static void serveFile(HttpExchange exchange, Path file) throws IOException {
        long size = Files.size(file);
        try (InputStream input = Files.newInputStream(file)) {
            exchange.getResponseHeaders().set("Content-Type", contentType(file));
            exchange.getResponseHeaders().set("Content-Disposition", "attachment");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(200, size);
            try (OutputStream output = exchange.getResponseBody()) {
                input.transferTo(output);
            }
        }
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".snbt") || name.endsWith(".txt") || name.endsWith(".md")) {
            return "text/plain; charset=utf-8";
        }
        if (name.endsWith(".json")) {
            return "application/json";
        }
        if (name.endsWith(".zip")) {
            return "application/zip";
        }
        // NBT and schematic formats are binary. The default also avoids
        // guessing a dangerous or misleading type for unknown exports.
        return "application/octet-stream";
    }

    private static void sendError(HttpExchange exchange, int status, String message) {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        try {
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } catch (IOException ignored) {
            // The client may have disconnected, or a streaming response may
            // already have committed its status and headers.
        }
    }

    private static String validateRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()
                || relativePath.startsWith("/") || relativePath.indexOf('\\') >= 0
                || relativePath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid relative export path");
        }
        for (String segment : relativePath.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Invalid relative export path");
            }
        }
        try {
            Path path = Path.of(relativePath);
            if (path.isAbsolute() || path.normalize().isAbsolute()) {
                throw new IllegalArgumentException("Invalid relative export path");
            }
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid relative export path", e);
        }
        return relativePath;
    }

    private static String urlHost(InetSocketAddress address) {
        String host = address.getHostString();
        // A wildcard listener is reachable through loopback for URLs handed
        // to a local user; it must not be advertised as a remote hostname.
        if (host.equals("0.0.0.0")) {
            return "127.0.0.1";
        }
        if (host.equals("::") || host.equals("0:0:0:0:0:0:0:0")) {
            return "::1";
        }
        return host;
    }
}
