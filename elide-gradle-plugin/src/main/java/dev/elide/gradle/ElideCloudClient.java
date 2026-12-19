package dev.elide.gradle;

import com.google.gson.*;
import org.gradle.api.GradleException;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** One owner per cache or publishing service. Only the Cloud CLI handles Keris signing. */
final class ElideCloudClient implements AutoCloseable {
    static final long LIMIT = 16L << 20;
    static final long ARTIFACT_LIMIT = 256L << 20;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private final String executable;
    private final String project;
    private final boolean organization, writable;
    private final int timeout;
    private String token;
    private long expires;

    ElideCloudClient(String executable, String project, boolean organization, boolean writable, int timeout) {
        this.executable = executable;
        this.project = project;
        this.organization = organization;
        this.writable = writable;
        this.timeout = timeout;
        if (!project.isEmpty() && !project.matches("[a-z0-9_-]{1,128}"))
            throw new GradleException("Invalid Cloud project. Use lowercase letters, digits, underscores and hyphens.");
        if (organization && project.isEmpty()) throw new GradleException("Organization sharing requires a project.");
    }

    private synchronized String lease() {
        if (project.isEmpty()) return null; // CLI uses an explicit lease or an enrolled cache device.
        if (token != null && System.currentTimeMillis() + 15000 < expires) return token;
        var response = call("build", "lease", Map.of("body", Map.of("project", project,
                "sharing", organization ? "org" : "user", "writable", writable)), null);
        try {
            String fresh = string(response, "token");
            long until = number(response, "expiresAt");
            if (!fresh.matches("[a-f0-9]{64}") || until <= System.currentTimeMillis()) throw new IllegalArgumentException();
            expires = until;
            return token = fresh;
        } catch (RuntimeException invalid) {
            throw new GradleException("Invalid or expired Cloud build lease.");
        }
    }

    JsonObject object(String group, String operation, Map<String, String> path, String... flags) {
        return call(group, operation, Map.of("path", path), lease(), flags);
    }

    void upload(Map<String,String> path, Map<String,Object> metadata, Path file, String digest, Path work)
            throws IOException {
        long size = Files.size(file);
        if (size <= LIMIT) {
            call("artifacts", "put", Map.of("path", path, "metadata", metadata), lease(), "--input", file.toString());
            return;
        }
        String remote = "artifacts/" + path.get("build") + "/" + path.get("kind") + "/" + path.get("filename");
        // Keep only a random session identifier across failed attempts. The service also binds it
        // to the tenant, path, size and digest. A changed file starts a different upload.
        String identity = remote + ":" + digest + ":" + metadata.get("lifecycle");
        Path state = work.resolve(UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".upload");
        if (!Files.exists(state)) Files.writeString(state, UUID.randomUUID().toString().replace("-", ""),
                StandardOpenOption.CREATE_NEW);
        String id = Files.readString(state);
        if (!id.matches("[a-f0-9]{32}")) throw new GradleException("Invalid upload state. Clean the task's build directory.");
        var session = call("uploads", "create", Map.of("body", Map.of("id", id, "path", remote,
                "size", size, "digest", digest, "metadata", metadata)), lease());
        long partBytes = number(session, "partBytes");
        String status = string(session, "state");
        if (!string(session, "id").equals(id) || partBytes < 1 || partBytes > LIMIT
                || (size - 1) / partBytes >= 1024 || !Set.of("pending", "complete").contains(status))
            throw new GradleException("Invalid Cloud upload session.");
        int chunk = (int) partBytes;
        var key = Map.of("upload", id);
        if (!status.equals("complete")) {
            var existing = new HashMap<Integer,String>();
            var info = object("uploads", "get", key);
            if (!id.equals(string(info, "id")) || !"pending".equals(string(info, "state"))
                    || !info.has("parts") || !info.get("parts").isJsonArray())
                throw new GradleException("Invalid Cloud resume session.");
            for (var item : info.getAsJsonArray("parts")) {
                if (!item.isJsonObject()) throw invalidResponse();
                var part = item.getAsJsonObject();
                long n = number(part, "number");
                String hash = string(part, "digest");
                if (n < 1 || n > (size - 1) / chunk + 1 || !hash.matches("[a-f0-9]{64}")
                        || number(part, "size") != Math.min(chunk, size - (n - 1) * chunk)
                        || existing.put((int) n, hash) != null)
                    throw new GradleException("Invalid Cloud upload part list.");
            }
            Path temp = Files.createTempFile(work, "part", ".bin");
            try (var input = Files.newInputStream(file)) {
                for (int n = 1; (long) (n - 1) * chunk < size; n++) {
                    Files.write(temp, input.readNBytes(chunk));
                    if (existing.containsKey(n)) {
                        if (!ElideDownloader.sha256(temp).equals(existing.get(n)))
                            throw new GradleException("Previously uploaded part has an unexpected digest.");
                    } else {
                        object("uploads", "part", Map.of("upload", id, "part", Integer.toString(n)),
                                "--input", temp.toString());
                    }
                }
            } finally { Files.deleteIfExists(temp); }
            call("uploads", "complete", Map.of("path", key, "body", Map.of()), lease());
        }
        Files.deleteIfExists(state);
    }

    void download(Map<String,String> path, Path file) throws IOException {
        var head = object("artifacts", "head", path);
        String length = string(headers(head), "content-length");
        if (!length.matches("[0-9]{1,10}")) throw invalidResponse();
        long size = Long.parseLong(length);
        if (size < 0 || size > ARTIFACT_LIMIT) throw new GradleException("Invalid Cloud object length.");
        String etag = string(headers(head), "etag");
        if (!etag.matches("\"[a-f0-9]{64}\"")) throw invalidResponse();
        long chunk = 32L << 20;
        Path part = file.resolveSibling("chunk");
        try (var output = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
            for (long offset = 0; offset < size; offset += chunk) {
                long end = Math.min(size, offset + chunk);
                var envelope = new HashMap<String, Object>();
                envelope.put("path", path);
                if (size > chunk) envelope.put("range", "bytes=" + offset + "-" + (end - 1));
                var receipt = call("artifacts", "get", envelope, lease(), "--output", part.toString());
                var fields = headers(receipt);
                if (!etag.equals(string(fields, "etag"))) throw new GradleException("Cloud object changed during download.");
                if (size > chunk && !("bytes " + offset + "-" + (end - 1) + "/" + size)
                        .equals(string(fields, "content-range")))
                    throw new GradleException("Unexpected Cloud download range.");
                if (Files.size(part) != end - offset) throw new GradleException("Unexpected Cloud object length.");
                Files.copy(part, output);
                Files.delete(part);
            }
        } finally { Files.deleteIfExists(part); }
        verify(head, ElideDownloader.sha256(file));
    }

    void trace(String payload) {
        call("telemetry", "traces", Map.of("body", JsonParser.parseString(payload)), null);
    }

    private static CompletableFuture<byte[]> drain(InputStream input) {
        var future = new CompletableFuture<byte[]>();
        Thread thread = new Thread(() -> {
            try (input) {
                byte[] data = input.readNBytes(65537);
                input.transferTo(OutputStream.nullOutputStream());
                future.complete(data);
            } catch (IOException e) { future.completeExceptionally(e); }
        }, "elide-cloud-response");
        thread.setDaemon(true);
        thread.start();
        return future;
    }

    private JsonObject call(String group, String action, Object envelope, String lease, String... flags) {
        var args = new ArrayList<>(List.of(executable, group, action, "--json", "-"));
        args.addAll(List.of(flags));
        var builder = new ProcessBuilder(args);
        var env = builder.environment();
        env.remove("ELIDE_MAVEN_ACCESS_TOKEN");
        if (lease != null) env.put("ELIDE_CLOUD_BUILD_LEASE", lease);
        if (!action.equals("lease") && !group.equals("telemetry")) env.remove("ELIDE_CLOUD_ACCESS_TOKEN");
        if (group.equals("telemetry") || action.equals("lease")) env.remove("ELIDE_CLOUD_BUILD_LEASE");
        Process process = null;
        try {
            process = builder.start();
            var out = drain(process.getInputStream());
            var err = drain(process.getErrorStream());
            byte[] body = new Gson().toJson(envelope).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var stdin = process.getOutputStream();
            Thread writer = new Thread(() -> {
                try (stdin) { stdin.write(body); } catch (IOException ignored) {}
            }, "elide-cloud-request");
            writer.setDaemon(true);
            writer.start();
            if (!process.waitFor(timeout, TimeUnit.MILLISECONDS)) throw new GradleException("Cloud CLI timed out.");
            if (process.exitValue() == 3) throw new GradleException(
                    "Cloud access denied. Check lease scope and expiry or run elide-cloud auth enroll for private caching.");
            boolean ok = process.exitValue() == 0;
            var bytes = (ok ? out : err).get(1, TimeUnit.SECONDS);
            if (bytes.length > 65536) throw new IOException();
            var result = response(bytes);
            if (ok) return result;
            if (!result.has("error") || !result.get("error").isJsonObject()) throw invalidResponse();
            String message = string(result.getAsJsonObject("error"), "message");
            if (action.equals("gradle-get") && message.matches("HTTP 404( .*)?")) return null;
            if (group.equals("uploads") && message.startsWith("HTTP 410"))
                throw new GradleException("Upload expired or object deleted. Clean the build directory and use a fresh build ID.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new GradleException("Cloud operation interrupted.");
        } catch (IOException | ExecutionException | TimeoutException | JsonParseException |
                 IllegalStateException | NullPointerException ignored) {
            // Never propagate CLI responses or command lines into Gradle logs or scans.
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
        throw new GradleException("Cloud " + group + " " + action + " failed. Check elide-cloud installation and permissions.");
    }

    static JsonObject response(byte[] bytes) {
        try {
            var value = JSON.fromJson(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), JsonObject.class);
            if (value != null) return value;
        } catch (JsonParseException invalid) {
            // Parser diagnostics can include untrusted response data.
        }
        throw invalidResponse();
    }

    private static GradleException invalidResponse() {
        return new GradleException("Invalid Cloud response.");
    }

    private static JsonObject headers(JsonObject result) {
        if (!result.has("headers") || !result.get("headers").isJsonObject()) throw invalidResponse();
        return result.getAsJsonObject("headers");
    }

    private static long number(JsonObject result, String key) {
        var value = result.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[0-9]{1,18}")) throw invalidResponse();
        return value.getAsLong();
    }

    static String string(JsonObject result, String key) {
        var value = result.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw invalidResponse();
        return value.getAsString();
    }

    static void verify(JsonObject response, String digest) {
        if (!("\"" + digest + "\"").equals(string(headers(response), "etag")))
            throw new GradleException("Cloud object SHA-256 mismatch.");
    }

    @Override public synchronized void close() {
        if (token == null) return;
        try { call("build", "revoke-lease", Map.of(), token); }
        catch (RuntimeException ignored) { /* Short-lived server lease expires automatically. */ }
        finally { token = null; }
    }
}
