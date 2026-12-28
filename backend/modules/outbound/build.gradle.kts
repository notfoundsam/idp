plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:federation"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.jackson.module.kotlin)
    implementation(libs.slf4j.api)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.spring.jdbc)
    testImplementation(libs.logback.classic)
    testImplementation(libs.testcontainers)

    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesImplementation(libs.jackson.module.kotlin)
}

// EgressProxyTest builds the proxy of the environments in AWS from this folder.
tasks.test {
    val proxy = rootDir.resolve("../infra/egress-proxy").canonicalFile
    inputs.dir(proxy).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("idp.egressProxy.dir", proxy.path)
}
