package dev.elide.gradle;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** Reads the versioned Elide coverage sidecar. Unmeasured branches are never counted as zero. */
final class ElideCoverage {
    private static final long MAX_SIZE = 8 * 1024 * 1024;

    static String render(Path working, Path file, Double minimum) throws IOException {
        return render(working, file, minimum, null, Set.of());
    }

    static String render(Path working, Path file, Double minimum, Double branchMinimum,
                         Set<String> engines) throws IOException {
        if (!Files.isRegularFile(file)) return "Elide did not produce a coverage report";
        if (Files.size(file) > MAX_SIZE) return "Elide coverage exceeds 8 MiB";
        try {
            return convert(working.toRealPath(), file, new Gson().fromJson(Files.readString(file), JsonObject.class),
                    minimum, branchMinimum, engines);
        } catch (JsonParseException | IllegalArgumentException | IllegalStateException |
                 NullPointerException | UnsupportedOperationException malformed) {
            return "Invalid Elide coverage report";
        }
    }

    private static String convert(Path root, Path file, JsonObject doc, Double minimum,
                                  Double branchMinimum, Set<String> engines) throws IOException {
        if (!"1".equals(doc.get("version").toString())) return "Unsupported Elide coverage version";
        boolean complete = bool(doc, "complete");
        StringBuilder html = new StringBuilder("<!doctype html><meta charset=utf-8><title>Elide coverage</title>"
                + "<h1>Elide coverage</h1><table><tr><th>File<th>Lines<th>Branches<th>Source digest</tr>");
        StringBuilder lcov = new StringBuilder();
        int hit = 0, total = 0;
        long allBranches = 0, allBranchHits = 0;
        var missing = new TreeSet<>(engines);
        var sources = new HashSet<Path>();
        for (var item : doc.getAsJsonArray("files")) {
            var source = item.getAsJsonObject();
            String name = source.get("path").getAsString();
            Path path = root.resolve(name).normalize();
            if (name.isBlank() || Path.of(name).isAbsolute() || !path.startsWith(root)
                    || !sources.add(path) || name.contains("\n") || name.contains("\r")) {
                return "Invalid or duplicate coverage source";
            }
            String verified = "unknown";
            if (source.has("sourceDigest")) {
                var digest = source.getAsJsonObject("sourceDigest");
                if (!"sha256-utf16be".equals(digest.get("algorithm").getAsString())) {
                    return "Unsupported coverage source digest";
                }
                if (Files.isRegularFile(path) && path.toRealPath().startsWith(root)
                        && hash(path).equalsIgnoreCase(digest.get("value").getAsString())) {
                    verified = "matched";
                } else {
                    verified = "mismatch";
                    complete = false;
                }
            }
            var lines = new HashSet<Integer>();
            int covered = 0;
            long branchHits = 0, branches = 0;
            boolean measured = false;
            lcov.append("SF:").append(name).append('\n');
            for (var entry : source.getAsJsonArray("lines")) {
                var row = entry.getAsJsonObject();
                int line = Integer.parseInt(row.get("line").toString());
                if (line <= 0 || !lines.add(line)) return "Invalid or duplicate coverage line";
                boolean passed = bool(row, "covered");
                if (passed) covered++;
                lcov.append("DA:").append(line).append(passed ? ",1\n" : ",0\n");
                if (row.has("branches")) {
                    var count = row.getAsJsonObject("branches");
                    int found = Integer.parseInt(count.get("total").toString());
                    int taken = Integer.parseInt(count.get("covered").toString());
                    if (taken < 0 || found < taken) return "Invalid coverage branch counts";
                    measured = true;
                    branchHits += taken;
                    branches += found;
                }
            }
            // A complete flag alone does not guarantee measurements for each engine in the TAP stream.
            if (!lines.isEmpty() && source.has("engine")) missing.remove(source.get("engine").getAsString());
            allBranches += branches;
            allBranchHits += branchHits;
            hit += covered;
            total += lines.size();
            html.append("<tr><td>").append(name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                    .append("<td>").append(covered).append('/').append(lines.size())
                    .append("<td>").append(measured ? branchHits + "/" + branches : "unknown")
                    .append("<td>").append(verified).append("</tr>");
            lcov.append("LF:").append(lines.size()).append("\nLH:").append(covered).append("\nend_of_record\n");
        }
        String problem = "";
        if (!complete || total == 0) problem = "Incomplete Elide coverage or stale source digest";
        else if (!missing.isEmpty()) problem = "Missing coverage for test engines: " + String.join(", ", missing);
        else if (minimum != null && (double) hit / total < minimum) {
            problem = String.format(Locale.ROOT, "Elide line coverage %.2f%% is below %.2f%%", hit * 100.0 / total, minimum * 100);
        } else if (branchMinimum != null && allBranches == 0) {
            problem = "No branch coverage measurements";
        } else if (branchMinimum != null && (double) allBranchHits / allBranches < branchMinimum) {
            problem = String.format(Locale.ROOT, "Elide branch coverage %.2f%% is below %.2f%%",
                    allBranchHits * 100.0 / allBranches, branchMinimum * 100);
        }
        html.append("</table><p>").append(hit).append(" of ").append(total).append(" measured lines covered.</p><p>")
                .append(problem).append("</p>");
        if (allBranches > 0) html.append("<p>").append(allBranchHits).append(" of ").append(allBranches)
                .append(" measured branches covered.</p>");
        Files.writeString(file.resolveSibling("index.html"), html);
        Files.writeString(file.resolveSibling("lcov.info"), lcov);
        return problem;
    }

    private static boolean bool(JsonObject object, String key) {
        if (!object.getAsJsonPrimitive(key).isBoolean()) throw new IllegalArgumentException(key);
        return object.get(key).getAsBoolean();
    }

    private static String hash(Path source) throws IOException {
        try {
            byte[] bytes = Files.readString(source).getBytes(StandardCharsets.UTF_16BE);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
