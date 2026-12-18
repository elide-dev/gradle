package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.util.GradleVersion;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs a single Elide test suite. Register additional tasks of this type for independent suites.
 * Each run collects TAP, JUnit XML and, on Gradle 8.13 and newer, Gradle test results.
 */
@DisableCachingByDefault(because = "External tests may access services and read undeclared inputs.")
public abstract class ElideTest extends ElideReportingCommand {
    /** Creates a suite with sequential discovery and no filters. */
    public ElideTest() {
        getOutputs().upToDateWhen(task -> false);
        getConcurrency().convention(1);
        getCoverage().convention(false);
        getFailOnNoTests().convention(true);
    }

    /** Suite directory containing TAP, XML, optional HTML and coverage reports. */
    @OutputDirectory public abstract DirectoryProperty getReportDirectory();

    /** Native Gradle test data on Gradle 8.13 and newer. */
    @OutputDirectory public abstract DirectoryProperty getBinaryResultsDirectory();

    /** Test files and directories relative to the working directory. Defaults to project discovery. */
    @Input public abstract ListProperty<String> getPaths();

    /** Regular expression applied to test names. */
    @Input @Optional public abstract Property<String> getNamePattern();

    /** JavaScript CEL filter over test name, parents and file. */
    @Input @Optional public abstract Property<String> getWhere();

    /** JVM selectors with class, method or package prefixes. */
    @Input public abstract ListProperty<String> getSelectors();

    /** JUnit tag expressions to include. */
    @Input public abstract ListProperty<String> getIncludeTags();

    /** JUnit tag expressions to exclude. */
    @Input public abstract ListProperty<String> getExcludeTags();

    /** Stop after this many failures. Set to one for fail-fast. */
    @Input @Optional public abstract Property<Integer> getBail();

    /** Maximum duration per test in milliseconds. Use the Gradle timeout for the whole suite. */
    @Input @Optional public abstract Property<Integer> getTestTimeoutMillis();

    /** Maximum concurrent JS files or JVM classes. Defaults to one. */
    @Input public abstract Property<Integer> getConcurrency();

    /** Fail on an empty TAP plan. Defaults to true. */
    @Input public abstract Property<Boolean> getFailOnNoTests();

    /** Request and validate Elide coverage. Defaults to false. */
    @Input public abstract Property<Boolean> getCoverage();

    /** Minimum measured line coverage as a ratio from zero to one. Enables coverage. */
    @Input @Optional public abstract Property<Double> getMinimumLineCoverage();

    /** Minimum measured branch coverage. Enabling it requires at least one measured branch. */
    @Input @Optional public abstract Property<Double> getMinimumBranchCoverage();

    @Inject protected abstract FileSystemOperations getFileSystemOperations();
    @Inject protected abstract ObjectFactory getObjects();

    private List<String> arguments(Path suites, boolean coverage) {
        var args = new ArrayList<String>();
        args.add("test");
        // The global --coverage option on RC1 leaves JS test measurements empty.
        if (coverage) args.add("--coverage");
        args.addAll(List.of("--reporter=tap", "--reporter-outfile=" + suites));
        if (getNamePattern().isPresent()) args.add("--test-name-pattern=" + getNamePattern().get());
        if (getWhere().isPresent()) args.add("--where=" + getWhere().get());
        getSelectors().get().forEach(value -> args.add("--select=" + value));
        getIncludeTags().get().forEach(value -> args.add("--include-tag=" + value));
        getExcludeTags().get().forEach(value -> args.add("--exclude-tag=" + value));
        positive(args, "--concurrency", getConcurrency());
        // RC1 forwards bare --bail to JUnit, but ignores the equivalent --bail=1.
        if (getBail().getOrElse(0) == 1) args.add("--bail");
        else positive(args, "--bail", getBail());
        positive(args, "--test-timeout", getTestTimeoutMillis());
        for (String path : getPaths().get()) {
            if (path.isBlank() || path.startsWith("-")) {
                throw new GradleException("Expected a test file or directory, received '" + path + "'");
            }
            args.add(path);
        }
        return args;
    }

    private static void positive(List<String> args, String flag, Property<Integer> value) {
        if (!value.isPresent()) return;
        if (value.get() < 1) throw new GradleException(flag + " must be positive");
        args.add(flag + "=" + value.get());
    }

    /** Executes the selected tests once and publishes reports before checking the result. */
    @TaskAction
    public void runSuite() throws IOException {
        Path directory = getReportDirectory().get().getAsFile().toPath();
        Path working = getWorkingDirectory().get().getAsFile().toPath();
        Double minimum = getMinimumLineCoverage().getOrNull();
        if (minimum != null && !(minimum >= 0 && minimum <= 1)) {
            throw new GradleException("minimumLineCoverage must be between 0 and 1");
        }
        Double branchMinimum = getMinimumBranchCoverage().getOrNull();
        if (branchMinimum != null && !(branchMinimum >= 0 && branchMinimum <= 1)) {
            throw new GradleException("minimumBranchCoverage must be between 0 and 1");
        }
        boolean coverage = getCoverage().get() || minimum != null || branchMinimum != null;
        var args = arguments(directory.resolve("suites"), coverage);
        var reportArgs = new ArrayList<String>();
        try (var invocation = prepareReports("test", coverage, true, reportArgs)) {
            args.addAll(args.indexOf("test") + 1, reportArgs);
            executeSuite(args, directory, working, coverage, minimum, branchMinimum);
        }
    }

    private void executeSuite(List<String> args, Path directory, Path working, boolean coverage,
            Double minimum, Double branchMinimum) throws IOException {
        var redaction = ElideExecTask.RedactionPolicy.create();
        var stderr = new ElideExecTask.BoundedOutputStream(redaction);
        var tap = new ElideTap(redaction::redact);
        // Remove stale files from previous test runs, including suites no longer selected.
        getFileSystemOperations().delete(spec -> spec.delete(
                directory.resolve("suites"), directory.resolve("html"), directory.resolve("coverage")));
        Files.createDirectories(directory);
        Path stream = directory.resolve("results.tap");
        Path xml = directory.resolve("TEST-" + getName() + ".xml");
        Files.deleteIfExists(xml);
        Path report = directory.resolve("coverage/coverage.json");
        if (coverage) Files.createDirectories(report.getParent());
        var started = Instant.now();
        int exit;
        try (var stdout = Files.newOutputStream(stream)) {
            exit = execElide(spec -> {
                spec.executable(getElideExecutable().get().getAsFile());
                spec.setWorkingDir(working.toFile());
                spec.args(args);
                spec.environment("ELIDE_TEST_METADATA", "1");
                spec.getEnvironment().remove("ELIDE_COVERAGE_REPORT");
                if (coverage) spec.environment("ELIDE_COVERAGE_REPORT", report.toString());
                spec.setStandardOutput(stdout);
                spec.setErrorOutput(stderr);
                spec.setIgnoreExitValue(true);
            }).getExitValue();
        } finally {
            Files.writeString(directory.resolve("stderr.log"), stderr.content());
        }
        try (var reader = Files.newBufferedReader(stream)) {
            tap.parse(reader);
        } catch (java.nio.charset.MalformedInputException invalid) {
            tap.fail("Elide produced invalid UTF-8 in the TAP stream");
        }
        if (exit != 0 && tap.failures() == 0) {
            tap.fail("Elide test process exited with code " + exit + "\n" + stderr.content());
        } else if (exit != 0 && !stderr.content().isBlank()) {
            getLogger().error("{}", stderr.content());
        }
        if (tap.results().isEmpty() && getFailOnNoTests().get()) tap.fail("No Elide tests discovered");
        if (coverage) {
            try {
                String problem = ElideCoverage.render(working, report, minimum, branchMinimum, tap.executedEngines());
                if (!problem.isEmpty()) tap.fail(problem);
            } catch (IOException | IllegalArgumentException e) {
                tap.fail("Cannot read Elide coverage report: " + e.getMessage());
            }
        }
        ElideTestXml.write(xml, getName(), tap);
        String summary = getName() + " finished with " + tap.failures() + " failures (Elide exit " + exit
                + "). Reports: " + directory + (tap.error().isEmpty() ? "" : "\n" + tap.error());
        if (tap.failures() > 0) getLogger().error(summary);
        if (GradleVersion.current().compareTo(GradleVersion.version("8.13")) >= 0) {
            getObjects().newInstance(ElideTestEvents.class).publish(this, tap, started);
        }
        if (tap.failures() > 0 || exit != 0) throw new org.gradle.api.tasks.VerificationException(summary);
    }
}
