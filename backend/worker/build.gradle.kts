plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.kotlin.spring)
}

dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.spring.boot.starter.mail)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(project(":shared-kernel"))
    implementation(project(":modules:tenancy"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:authentication"))
    implementation(project(":modules:federation"))
    implementation(project(":modules:audit"))
    implementation(project(":modules:operators"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:outbound"))
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(testFixtures(project(":modules:federation")))
    testImplementation(testFixtures(project(":modules:outbound")))
    testImplementation(libs.micrometer.registry.otlp)
    testImplementation(libs.nimbus.jose.jwt)
}

tasks.bootJar {
    archiveFileName = "worker.jar"
}

tasks.test {
    // Each fork starts containers of its own, so more of them would take longer.
    maxParallelForks = 2
}
