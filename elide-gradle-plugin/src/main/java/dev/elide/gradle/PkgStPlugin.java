package dev.elide.gradle;

import org.gradle.api.InvalidUserDataException;
import org.gradle.api.Plugin;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.artifacts.repositories.MavenArtifactRepository;
import org.gradle.api.initialization.Settings;
import org.gradle.api.initialization.resolve.RepositoriesMode;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;

/** Routes Plugin Portal and Maven Central resolution through pkg.st for the current build. */
public final class PkgStPlugin implements Plugin<Settings> {
    private static final URI PORTAL = URI.create("https://gradle.pkg.st");
    private static final URI CENTRAL = URI.create("https://maven.pkg.st");

    @Override
    public void apply(Settings settings) {
        var options = settings.getExtensions().create("pkgSt", PkgStSettings.class);
        // Wait for repositories declared anywhere in the settings script, including filtered ones.
        settings.getGradle().settingsEvaluated(evaluated -> {
            var dependencies = evaluated.getDependencyResolutionManagement();
            if (options.getStrict()) {
                dependencies.getRepositoriesMode().set(RepositoriesMode.FAIL_ON_PROJECT_REPOS);
            }
            route(evaluated.getPluginManagement().getRepositories(), true);
            route(dependencies.getRepositories(), false);
        });
    }

    private static void route(RepositoryHandler repositories, boolean plugins) {
        Set<URI> missing = new LinkedHashSet<>();
        if (plugins) {
            missing.add(PORTAL);
        }
        // Plugins frequently depend on libraries available only in Central.
        missing.add(CENTRAL);
        for (var repository : repositories.withType(MavenArtifactRepository.class)) {
            URI original = repository.getUrl();
            URI target = mirror(original);
            if (!target.equals(original)) {
                requireAnonymous(repository);
                repository.setUrl(target);
            }
            missing.removeIf(url -> url.equals(target) || url.resolve("/").equals(target));
        }
        for (URI url : missing) {
            repositories.maven(repository -> {
                repository.setName(url.getHost());
                repository.setUrl(url);
            });
        }
    }

    private static URI mirror(URI url) {
        String host = url.getHost();
        if (host == null || !"https".equalsIgnoreCase(url.getScheme())
                || (url.getPort() != -1 && url.getPort() != 443)) {
            return url;
        }
        String path = url.getRawPath();
        URI mirror;
        if ("plugins.gradle.org".equalsIgnoreCase(host) && ("/m2".equals(path) || "/m2/".equals(path))) {
            mirror = PORTAL;
        } else if (("repo.maven.apache.org".equalsIgnoreCase(host) || "repo1.maven.org".equalsIgnoreCase(host))
                && ("/maven2".equals(path) || "/maven2/".equals(path))) {
            mirror = CENTRAL;
        } else {
            return url;
        }
        if (url.getRawUserInfo() != null || url.getRawQuery() != null || url.getRawFragment() != null) {
            throw new InvalidUserDataException("pkg.st requires an anonymous public repository URL. "
                    + "Remove credentials, query parameters and fragments before enabling mirrors.");
        }
        return mirror;
    }

    private static void requireAnonymous(MavenArtifactRepository repository) {
        try {
            var credentials = repository.getCredentials();
            if (repository.getAuthentication().isEmpty()
                    && credentials.getUsername() == null && credentials.getPassword() == null) {
                // Gradle creates a password credentials object even on a read. Its HTTP client
                // rejects a null username. Keep both values empty, without preemptive authentication.
                credentials.setUsername("");
                credentials.setPassword("");
                return;
            }
        } catch (IllegalStateException inaccessible) {
            // Gradle rejects password access when another credential type is in use.
        }
        throw new InvalidUserDataException("pkg.st cannot redirect an authenticated public repository. "
                + "Remove authentication from the public repository and keep private repositories separate.");
    }
}
