package dev.elide.gradle;

import org.gradle.api.InvalidUserDataException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;

import javax.inject.Inject;
import java.util.*;

/**
 * Native reports for one invocation. Leave all properties unset to preserve the runtime defaults.
 * Use {@link #none()} to explicitly suppress embedded reports on runtimes that support report selection.
 */
public abstract class ElideReports {
    /** Controls one presentation or interchange format independently from instrumentation. */
    public static final class Format {
        private final Property<Boolean> required;
        private Format(ObjectFactory objects) { required = objects.property(Boolean.class); }

        /** Whether to include this format. An unset property leaves the format unselected. */
        public Property<Boolean> getRequired() { return required; }
    }

    private static final List<String> ORDER = List.of("html", "markdown", "junit", "lcov", "sarif");
    private final Map<String, Format> formats = new LinkedHashMap<>();

    @Inject protected abstract ObjectFactory getObjects();

    private Format format(String name) {
        return formats.computeIfAbsent(name, ignored -> new Format(getObjects()));
    }

    /** Dedicated output directory for this task. Defaults to build/reports/elide/embedded/taskName. */
    @Internal public abstract DirectoryProperty getOutputDirectory();

    /** Standalone HTML with local assets. */
    @Internal public Format getHtml() { return format("html"); }
    /** Markdown summary. */
    @Internal public Format getMarkdown() { return format("markdown"); }
    /** JUnit XML from Elide, separate from Gradle's TAP-derived XML. */
    @Internal public Format getJunitXml() { return format("junit"); }
    /** LCOV for an instrumented run. This does not request coverage collection. */
    @Internal public Format getLcov() { return format("lcov"); }
    /** Native SARIF for diagnostics. */
    @Internal public Format getSarif() { return format("sarif"); }

    /** An explicit selection replaces the per-format switches. */
    @Internal public abstract Property<String> getFormats();

    /** Enable all formats supported by this invocation. */
    public void all() { getFormats().set("all"); }
    /** Explicitly disable native reports. Existing Gradle and machine-readable outputs are unaffected. */
    public void none() { getFormats().set("none"); }

    /** Canonical CLI selection. An absent selection sends no report flags. */
    @Input @Optional public String getSelection() {
        String explicit = getFormats().getOrNull();
        if (explicit == null) {
            if (formats.values().stream().noneMatch(format -> format.required.isPresent())) return null;
            var selected = ORDER.stream().filter(formats::containsKey)
                    .filter(name -> formats.get(name).required.getOrElse(false)).toList();
            return selected.isEmpty() ? "none" : String.join(",", selected);
        }
        if (explicit.equals("none") || explicit.equals("all")) return explicit;
        var selected = new LinkedHashSet<String>();
        for (String token : explicit.split(",", -1)) {
            String format = token.strip();
            if (!ORDER.contains(format)) throw new InvalidUserDataException(
                    "Expected --reports=none, all, or comma-separated formats from " + ORDER + ".");
            selected.add(format);
        }
        return String.join(",", ORDER.stream().filter(selected::contains).toList());
    }

    boolean producesFiles() {
        String selected = getSelection();
        return selected != null && !selected.equals("none");
    }

    void validate(String command, boolean coverage) {
        var selection = getSelection();
        if (selection == null) return;
        var allowed = switch (command) {
            case "test" -> Set.of("html", "markdown", "junit", "lcov");
            case "check" -> Set.of("html", "markdown", "sarif");
            case "build" -> Set.copyOf(ORDER);
            default -> throw new InvalidUserDataException("Embedded reports are not supported by " + command + ".");
        };
        if (selection.equals("none") || selection.equals("all")) return;
        for (String format : selection.split(",")) {
            if (!allowed.contains(format)) throw new InvalidUserDataException(
                    "Elide " + command + " does not support " + format + " reports.");
            if (command.equals("test") && format.equals("lcov") && !coverage)
                throw new InvalidUserDataException("Enable coverage on this Elide test suite before requesting LCOV.");
        }
    }
}
