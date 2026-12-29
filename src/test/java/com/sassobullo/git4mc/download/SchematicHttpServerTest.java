package com.sassobullo.git4mc.download;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchematicHttpServerTest {
    @TempDir
    Path tempDir;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private Path exportDirectory;
    private SchematicHttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        exportDirectory = Files.createDirectories(tempDir.resolve("exports"));
        Files.write(exportDirectory.resolve("demo.nbt"), new byte[]{1, 2, 3, 4});
        server = new SchematicHttpServer(
                exportDirectory, new SchematicHttpConfig(true, "127.0.0.1", 0));
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void servesOnlyFilesAndEscapesDownloadPaths() throws Exception {
        Path nested = Files.createDirectories(exportDirectory.resolve("nested"));
        Files.writeString(nested.resolve("my schematic.snbt"), "schema", StandardCharsets.UTF_8);

        URI uri = server.downloadUri("nested/my schematic.snbt");
        assertEquals("/nested/my%20schematic.snbt", uri.getRawPath());
        HttpResponse<byte[]> response = get(uri);

        assertEquals(200, response.statusCode());
        assertEquals("schema", new String(response.body(), StandardCharsets.UTF_8));
        assertEquals("text/plain; charset=utf-8",
                response.headers().firstValue("Content-Type").orElseThrow());

        HttpResponse<byte[]> binary = get(server.downloadUri("demo.nbt"));
        assertEquals(200, binary.statusCode());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, binary.body());
        assertEquals("application/octet-stream",
                binary.headers().firstValue("Content-Type").orElseThrow());
    }

    @Test
    void returnsUsefulErrorsForMissingFilesAndOtherMethods() throws Exception {
        HttpResponse<byte[]> missing = get(server.downloadUri("missing.nbt"));
        assertEquals(404, missing.statusCode());

        HttpResponse<byte[]> post = request(server.downloadUri("demo.nbt"), "POST");
        assertEquals(405, post.statusCode());
        assertEquals("GET", post.headers().firstValue("Allow").orElseThrow());
    }

    @Test
    void rejectsTraversalAndSymbolicLinksOutsideExportDirectory() throws Exception {
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "do not expose", StandardCharsets.UTF_8);
        int port = server.downloadUri("demo.nbt").getPort();

        HttpResponse<byte[]> traversal = get(URI.create(
                "http://127.0.0.1:" + port + "/%2e%2e/secret.txt"));
        assertNotEquals(200, traversal.statusCode());
        assertFalse(new String(traversal.body(), StandardCharsets.UTF_8).contains("do not expose"));

        Files.createSymbolicLink(exportDirectory.resolve("escape.txt"), secret);
        HttpResponse<byte[]> symlink = get(server.downloadUri("escape.txt"));
        assertNotEquals(200, symlink.statusCode());
        assertFalse(new String(symlink.body(), StandardCharsets.UTF_8).contains("do not expose"));
    }

    @Test
    void disabledConfigurationDoesNotOpenAListenerAndStopIsIdempotent() throws Exception {
        server.stop();
        server.stop();
        assertFalse(server.isRunning());
        assertThrows(IllegalStateException.class, () -> server.downloadUri("demo.nbt"));

        server.start();
        assertTrue(server.isRunning());
        assertEquals(200, get(server.downloadUri("demo.nbt")).statusCode());

        SchematicHttpServer disabled = new SchematicHttpServer(
                exportDirectory, SchematicHttpConfig.disabled());
        disabled.start();
        assertFalse(disabled.isRunning());
        assertThrows(IllegalStateException.class, () -> disabled.downloadUri("demo.nbt"));
        disabled.close();
    }

    @Test
    void rejectsWildcardAndNonLoopbackHosts() {
        // Wildcard addresses and non-loopback literals. 192.0.2.1 and 10.0.0.1
        // are documentation ranges, so no DNS lookup is needed: the host is
        // rejected by the configuration before any resolution happens.
        for (String host : new String[]{
                "0.0.0.0", "::", "*", "0:0:0:0:0:0:0:0", "::0.0.0.0",
                "192.0.2.1", "10.0.0.1", "172.16.0.1", "8.8.8.8",
                "128.0.0.1", "127.256.0.1"}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> new SchematicHttpConfig(true, host, 0),
                    "Expected host to be rejected: " + host);
            assertTrue(error.getMessage().contains(host),
                    "Error should name the rejected host: " + error.getMessage());
            assertTrue(error.getMessage().toLowerCase().contains("loopback"),
                    "Error should mention the loopback policy: " + error.getMessage());
        }
    }

    @Test
    void rejectsNonLoopbackHostNamesWithoutResolvingThem() {
        // Policy: only the literal "localhost" is accepted as a name. Every
        // other hostname is rejected deterministically, without DNS, so a
        // tampered or corrupt http.properties cannot point the listener at an
        // external interface.
        for (String host : new String[]{"example.com", "myserver.local", "LOCALHOSTX"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new SchematicHttpConfig(true, host, 0),
                    "Expected hostname to be rejected: " + host);
        }
        // Validation applies even when the listener is disabled: a persisted
        // configuration with a bad host is invalid, not silently loadable.
        assertThrows(IllegalArgumentException.class,
                () -> new SchematicHttpConfig(false, "0.0.0.0", 80));
    }

    @Test
    void acceptsLoopbackLiteralsAndTheLocalhostName() {
        // Construction alone proves the policy; no sockets are opened here.
        assertDoesNotThrow(() -> new SchematicHttpConfig(true, "127.0.0.1", 0));
        assertDoesNotThrow(() -> new SchematicHttpConfig(true, "127.5.6.7", 8080));
        assertDoesNotThrow(() -> new SchematicHttpConfig(true, "::1", 0));
        assertDoesNotThrow(() -> new SchematicHttpConfig(true, "localhost", 0));
        assertDoesNotThrow(() -> new SchematicHttpConfig(true, "LOCALHOST", 0));
        // Whitespace around a valid host is trimmed before validation.
        assertEquals("127.0.0.1", new SchematicHttpConfig(true, " 127.0.0.1 ", 0).host());
    }

    @Test
    void servesDownloadsOnALoopbackLiteralOtherThan127001() throws Exception {
        // 127.0.0.0/8 is local on the platforms we support, so binding a
        // different loopback literal exercises the accepted-host path end to
        // end. Port 0 keeps this independent of the default listener above.
        try (SchematicHttpServer alt = new SchematicHttpServer(
                exportDirectory, new SchematicHttpConfig(true, "127.0.0.7", 0))) {
            alt.start();
            assertTrue(alt.isRunning());
            HttpResponse<byte[]> response = get(alt.downloadUri("demo.nbt"));
            assertEquals(200, response.statusCode());
            assertArrayEquals(new byte[]{1, 2, 3, 4}, response.body());
        }
    }

    private HttpResponse<byte[]> get(URI uri) throws Exception {
        return request(uri, "GET");
    }

    private HttpResponse<byte[]> request(URI uri, String method) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }
}
