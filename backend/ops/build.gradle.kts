plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.kotlin.spring)
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.jackson.module.kotlin)
    implementation(project(":shared-kernel"))
    implementation(project(":modules:tenancy"))
    implementation(project(":modules:audit"))
    implementation(project(":modules:operators"))
    implementation(project(":modules:catalog"))
    implementation(project(":audience:operator"))
    runtimeOnly(libs.postgresql)
    // For ServerKey of shared-kernel.
    runtimeOnly(libs.bouncycastle.pkix)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.micrometer.registry.otlp)
    testImplementation(libs.bouncycastle)
    testImplementation(libs.bouncycastle.pkix)
    testImplementation(libs.webauthn4j.core)
    testImplementation(libs.webauthn4j.test)
    testImplementation(libs.spring.test)
}

// The pages of frontend/apps/ops, which `make ops-web` builds, are the static files of the jar. A release passes -PrequireOpsWeb, so
// its jar never goes out without them; tests and the local environment, which mounts the pages, do without.
tasks.bootJar {
    archiveFileName = "ops.jar"
    val pages = rootProject.file("../frontend/apps/ops/dist")
    val required = providers.gradleProperty("requireOpsWeb").isPresent
    from(pages) { into("BOOT-INF/classes/static") }
    inputs.property("requireOpsWeb", required)
    doFirst {
        check(!required || pages.resolve("index.html").isFile) { "No pages of ops in $pages, run make ops-web first" }
    }
}

// OpsContractTest reads the contract, and OperatorPagesTest the headers and caching of the static pages, so Gradle must rerun them
// when those change.
tasks.test {
    inputs.file(rootProject.file("../contracts/openapi/ops.yaml")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs
        .files(rootProject.files("../infra/web/security-headers.json", "../infra/web/spa-routes.json"))
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The tests name the host of ops, as a browser behind Traefik or the load balancer would.
    systemProperty("jdk.httpclient.allowRestrictedHeaders", "host")
}
