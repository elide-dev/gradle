package dev.elide.gradle;

import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.api.provider.Property;

/** Coordinates short-lived leases for one project and permission level. */
public abstract class ElideCloudService implements BuildService<ElideCloudService.Parameters>, AutoCloseable {
    /** Only non-secret settings are captured in the task graph. */
    public interface Parameters extends BuildServiceParameters, ElideCloudSettings {
        /** Whether this service can request write access. */
        Property<Boolean> getWritable();
    }
    private ElideCloudClient client;
    synchronized ElideCloudClient client() {
        var options = getParameters();
        if (client == null) client = new ElideCloudClient(options.getExecutable().get(),
                options.getProject().getOrElse(""), options.getOrganization().get(), options.getWritable().get(), 35000);
        return client;
    }
    @Override public synchronized void close() { if (client != null) client.close(); }
}
