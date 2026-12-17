plugins {
    // The plugin and catalog must share the same Maven Central build service classloader.
    alias(libs.plugins.maven.publish) apply false
}
