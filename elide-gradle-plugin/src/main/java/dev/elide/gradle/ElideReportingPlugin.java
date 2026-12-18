package dev.elide.gradle;

import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Transformer;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.component.ProjectComponentIdentifier;
import org.gradle.api.attributes.Attribute;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.VerificationType;
import org.gradle.api.tasks.testing.TestReport;
import org.gradle.util.GradleVersion;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Consumes verification artifacts from projects explicitly listed in {@code elideCheckReports}
 * and {@code elideTestReports}. The reporting project needs no Elide runtime or Java plugin.
 */
public final class ElideReportingPlugin implements Plugin<Project> {
    private static final Attribute<String> SOURCE_ROOT = Attribute.of("dev.elide.source-root", String.class);
    private static final String CHECKS = "elide-findings";
    private static final String TESTS = "elide-junit-xml";
    private static final String BINARY = "elide-gradle-test-results";

    static void publish(Project project) {
        var tasks = project.getTasks();
        var analysis = tasks.named("elideAnalyze", ElideAnalysis.class);
        var tests = tasks.named("elideTest", ElideTest.class);
        outgoing(project, "elideFindingsElements", CHECKS,
                analysis.flatMap(ElideAnalysis::getReportFile));
        outgoing(project, "elideTestElements", TESTS,
                tests.flatMap(task -> task.getReportDirectory().file("TEST-elideTest.xml")));
        if (supportsEvents()) {
            outgoing(project, "elideBinaryTestElements", BINARY,
                    tests.flatMap(ElideTest::getBinaryResultsDirectory));
        }
    }

    private static void outgoing(Project project, String name, String type, Object artifact) {
        var root = project.getRootDir().toPath();
        var module = project.getProjectDir().toPath();
        // The Gradle path can differ from the module's actual directory in settings.gradle.
        String prefix = module.startsWith(root) ? root.relativize(module).toString().replace('\\', '/') : "..";
        var variant = configuration(project, name, Role.PRODUCER);
        variant.configure(config -> {
            attributes(project, config, type);
            config.getAttributes().attribute(SOURCE_ROOT, prefix);
            config.getOutgoing().artifact(artifact);
        });
        // Gradle 7.4 does not discover lazily registered consumable variants during selection.
        // Realize only the configuration. Its task output and runtime remain lazy.
        if (GradleVersion.current().compareTo(GradleVersion.version("7.6")) < 0) variant.get();
    }

    /** Registers aggregation tasks and two dependency scopes in the reporting project. */
    @Override public void apply(Project project) {
        var checks = configuration(project, "elideCheckReports", Role.DEPENDENCIES);
        var tests = configuration(project, "elideTestReports", Role.DEPENDENCIES);
        var findings = incoming(project, "elideFindingsResults", CHECKS, checks);
        var xml = incoming(project, "elideTestResults", TESTS, tests);
        var build = project.getLayout().getBuildDirectory();
        project.getTasks().register("elideAggregateReports", ElideAggregateReports.class, task -> {
            task.setGroup("verification");
            task.setDescription("Combines selected modules' Elide findings and JUnit XML reports.");
            task.getDestinationDirectory().convention(build.dir("reports/elide/aggregate"));
            collect(task, findings.get(), false);
            collect(task, xml.get(), true);
        });
        if (supportsEvents()) {
            var binaries = incoming(project, "elideBinaryTestResults", BINARY, tests);
            project.getTasks().register("elideAggregateTestReport", TestReport.class, task -> {
                task.setGroup("verification");
                task.setDescription("Generates a Gradle HTML report for the selected Elide test suites.");
                task.getDestinationDirectory().set(build.dir("reports/elide/aggregate-tests"));
                task.getTestResults().from(binaries);
            });
        }
    }

    private static boolean supportsEvents() {
        return GradleVersion.current().compareTo(GradleVersion.version("8.13")) >= 0;
    }

    private static void collect(ElideAggregateReports task, Configuration configuration, boolean test) {
        task.getReportFiles().from(configuration);
        var artifacts = configuration.getIncoming().getArtifacts().getResolvedArtifacts();
        task.getReports().addAll(artifacts.map(new ReportFiles(test)));
    }

    // Gradle 7.4 stores this transform in the configuration cache and must be able to reload its class.
    private static final class ReportFiles implements
            Transformer<List<ElideAggregateReports.Report>, Set<ResolvedArtifactResult>> {
        private final boolean test;

        ReportFiles(boolean test) {
            this.test = test;
        }

        @Override public List<ElideAggregateReports.Report> transform(Set<ResolvedArtifactResult> results) {
            return results.stream().map(artifact -> {
                var id = artifact.getId().getComponentIdentifier();
                var prefix = artifact.getVariant().getAttributes().getAttribute(SOURCE_ROOT);
                if (!(id instanceof ProjectComponentIdentifier project) || prefix == null || prefix.equals("..")) {
                    throw new org.gradle.api.GradleException("Expected an Elide module in the build root, got " + id);
                }
                return new ElideAggregateReports.Report(project.getProjectPath(), prefix, test, artifact.getFile());
            }).sorted(Comparator.comparing(ElideAggregateReports.Report::getModule)).toList();
        }
    }

    private static NamedDomainObjectProvider<? extends Configuration> incoming(
            Project project, String name, String type, NamedDomainObjectProvider<? extends Configuration> scope) {
        var result = configuration(project, name, Role.CONSUMER);
        result.configure(config -> {
            attributes(project, config, type);
            config.extendsFrom(scope.get());
            config.setTransitive(false);
        });
        return result;
    }

    private static void attributes(Project project, Configuration configuration, String type) {
        var attributes = configuration.getAttributes();
        var objects = project.getObjects();
        attributes.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.VERIFICATION));
        attributes.attribute(VerificationType.VERIFICATION_TYPE_ATTRIBUTE, objects.named(VerificationType.class, type));
    }

    private enum Role { DEPENDENCIES, PRODUCER, CONSUMER }

    private static NamedDomainObjectProvider<? extends Configuration> configuration(
            Project project, String name, Role role) {
        var configs = project.getConfigurations();
        if (GradleVersion.current().compareTo(GradleVersion.version("8.4")) >= 0) {
            return switch (role) {
                case DEPENDENCIES -> configs.dependencyScope(name);
                case PRODUCER -> configs.consumable(name);
                case CONSUMER -> configs.resolvable(name);
            };
        }
        return configs.register(name, config -> {
            config.setCanBeConsumed(role == Role.PRODUCER);
            config.setCanBeResolved(role == Role.CONSUMER);
        });
    }
}
