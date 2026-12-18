package dev.elide.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;

/** Serves the rendered site at its configured mount path on the IPv4 loopback interface. */
@DisableCachingByDefault(because = "An interactive HTTP server must start on every request.")
public abstract class ElideSitePreview extends ElideCommand {
    /** The rendered output of the associated site task. */
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getSiteDirectory();

    /** Mount path used by links in the site. */
    @Input public abstract Property<String> getPrefix();

    /** Local TCP port. Defaults to 8080. */
    @Input public abstract Property<Integer> getPort();

    @Inject protected abstract FileSystemOperations getFileSystemOperations();

    /** Set the local preview port from the command line. */
    @Option(option = "port", description = "Local HTTP port from 1 to 65535.")
    public void previewPort(String value) {
        try {
            getPort().set(Integer.parseInt(value));
        } catch (NumberFormatException invalid) {
            throw new GradleException("Expected a numeric preview port from 1 to 65535.");
        }
    }

    /** Mount only the generated site in a private document root and run until cancelled. */
    @TaskAction public void preview() {
        int port = getPort().get();
        if (port < 1 || port > 65535) throw new GradleException("Expected a preview port from 1 to 65535.");
        String prefix = ElideStaticSite.validatePrefix(getPrefix().get());
        var root = getTemporaryDir().toPath().resolve("www");
        getFileSystemOperations().sync(spec -> {
            spec.into(root);
            if (prefix.equals("/")) spec.from(getSiteDirectory());
            else spec.from(getSiteDirectory(), child -> child.into(prefix.substring(1)));
        });
        getLogger().lifecycle("Previewing http://127.0.0.1:{}{}", port, prefix);
        getExecOperations().exec(spec -> {
            spec.executable(getElideExecutable().get().getAsFile());
            spec.workingDir(root);
            spec.args("--no-env", "--no-properties", "--no-color", "--no-otel",
                    "serve", "--no-tui", "--host=127.0.0.1", "--port=" + port, ".");
        }).assertNormalExitValue();
    }
}
