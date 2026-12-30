plugins {
    id("io.micronaut.build.internal.liquibase.test-suite-graal")
}

// Load the fixture as a named module on both the JVM and the native-image module path.
val loaderModule = sourceSets.create("loaderModule")
val loaderModuleArgs = listOf(
    "--module-path=" + loaderModule.java.classesDirectory.get().asFile.absolutePath,
    "--add-modules=example.migrations"
)

dependencies {
    runtimeOnly(mnSql.h2)
    testCompileOnly(loaderModule.output)
}

tasks.test {
    jvmArgs(loaderModuleArgs)
}

graalvmNative.binaries.named("test") {
    buildArgs.addAll(loaderModuleArgs)
}
