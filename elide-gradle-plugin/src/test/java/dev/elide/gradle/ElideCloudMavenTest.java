package dev.elide.gradle;

import com.sun.net.httpserver.HttpServer;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ElideCloudMavenTest {
    @TempDir Path folder;

    @ParameterizedTest
    @CsvSource({
        "denied, 1, HTTP 403",
        "redirect, 1, HTTP 307",
        "oversized, 1, Oversized Maven response",
        "malformed, 1, Invalid Cloud response",
        "missing, 1, Invalid Cloud response",
        "invalidId, 1, Invalid Maven nomination ID",
        "digest, 2, Maven digest mismatch",
        "wrongRelease, 3, Maven promotion was not confirmed",
        "pending, 3, Maven promotion was not confirmed"
    })
    void publicationStopsAtFirstInvalidReceipt(String fault, int expected, String reason) throws Exception {
        var id = "a".repeat(64);
        var sha = ElideDownloader.sha256(Files.writeString(folder.resolve("lib-1.pom"), "pom"));
        var assets = List.of(new ElideCloudMaven.Asset("lib-1.pom", sha, 3));
        var seen = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                seen.add(exchange.getRequestURI().getPath());
                int status = 200;
                String reply = seen.size() == 2 ? "{\"sha256\":\"" + sha + "\"}" : "{\"releaseId\":\"" + id + "\"}";
                if (seen.size() == expected) {
                    reply = switch (fault) {
                        case "denied" -> { status = 403; yield "private-response"; }
                        case "redirect" -> {
                            status = 307;
                            exchange.getResponseHeaders().set("Location", "/trap");
                            yield "private-response";
                        }
                        case "oversized" -> " ".repeat(65537);
                        case "malformed" -> "{'releaseId':'private-response'}";
                        case "missing" -> "{}";
                        case "invalidId" -> "{\"releaseId\":\"private-response\"}";
                        case "digest" -> "{\"sha256\":\"private-response\"}";
                        case "wrongRelease" -> "{\"releaseId\":\"private-response\",\"state\":\"promoted\"}";
                        default -> "{\"releaseId\":\"" + id + "\",\"state\":\"pending\"}";
                    };
                }
                byte[] bytes = reply.getBytes();
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/releases";
            var error = assertThrows(GradleException.class, () ->
                    ElideCloudMaven.transfer(root, "synthetic", folder, assets, "{}".getBytes(), true));
            assertTrue(error.getMessage().contains(reason), error::getMessage);
            assertFalse(error.getMessage().contains("private-response"));
            assertNull(error.getCause());
            assertEquals(List.of("/releases", "/releases/" + id + "/blobs/" + sha,
                    "/releases/" + id + "/promote").subList(0, expected), seen);
        } finally { server.stop(0); }
    }

    @Test void nominationVerifiesBytesAndOnlyPromotesOnRequest() throws Exception {
        var id = "a".repeat(64);
        var file = Files.writeString(folder.resolve("lib-1.pom"), "pom");
        var sha = ElideDownloader.sha256(file);
        var assets = List.of(new ElideCloudMaven.Asset("lib-1.pom", sha, 3));
        var seen = new CopyOnWriteArrayList<String>();
        var conflict = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases", exchange -> {
            try (exchange) {
                assertEquals("Bearer synthetic", exchange.getRequestHeaders().getFirst("Authorization"));
                var request = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
                seen.add(request);
                var input = new String(exchange.getRequestBody().readAllBytes());
                boolean put = request.startsWith("PUT");
                if (put) assertEquals("pom", input);
                byte[] reply = (put ? "{\"sha256\":\"" + sha + "\"}" :
                        "{\"releaseId\":\"" + id + "\",\"state\":\"promoted\"}").getBytes();
                exchange.sendResponseHeaders(conflict.get() && put ? 409 : 200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort() + "/releases";
            assertEquals(id, ElideCloudMaven.transfer(root, "synthetic", folder, assets, "{}".getBytes(), false));
            assertEquals(List.of("POST /releases", "PUT /releases/" + id + "/blobs/" + sha), seen);
            seen.clear();
            var operations = new ArrayList<String>();
            ElideCloudMaven.transfer(root, "synthetic", folder, assets, "{}".getBytes(), true,
                    (operation, start, failed) -> {
                        assertFalse(failed);
                        operations.add(operation);
                    });
            assertEquals(List.of("elide.maven.nominate", "elide.maven.upload", "elide.maven.promote"), operations);
            assertEquals("POST /releases/" + id + "/promote", seen.get(2));
            seen.clear();
            conflict.set(true);
            var error = assertThrows(GradleException.class, () ->
                    ElideCloudMaven.transfer(root, "synthetic", folder, assets, "{}".getBytes(), true));
            assertTrue(error.getMessage().contains("409"));
            assertEquals(2, seen.size());
        } finally { server.stop(0); }
    }
}
