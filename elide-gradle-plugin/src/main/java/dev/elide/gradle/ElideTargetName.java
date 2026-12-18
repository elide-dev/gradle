package dev.elide.gradle;

import org.gradle.api.InvalidUserDataException;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Reversible Gradle task suffixes. Reserve plus for the Elide workspace separator. */
final class ElideTargetName {
    private ElideTargetName() {}

    static String canonical(String name) {
        if (name != null && name.startsWith(":")) name = name.substring(1);
        if (name == null || name.isBlank() || name.startsWith("-") || name.startsWith(":")
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new InvalidUserDataException("Expected an Elide target name, such as 'compile' or 'core:compile'.");
        }
        return name;
    }

    static String encode(String target) {
        String encoded = URLEncoder.encode(target, StandardCharsets.UTF_8)
                .replace("+", "%20").replace("*", "%2A").replace("%3A", "+");
        return encoded.endsWith(".") ? encoded.substring(0, encoded.length() - 1) + "%2E" : encoded;
    }

    static String decode(String suffix) {
        try {
            String name = canonical(URLDecoder.decode(suffix.replace('+', ':'), StandardCharsets.UTF_8));
            return encode(name).equals(suffix) ? name : null;
        } catch (IllegalArgumentException | InvalidUserDataException invalid) {
            return null;
        }
    }
}
