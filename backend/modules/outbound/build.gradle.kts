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

    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesImplementation(libs.jackson.module.kotlin)
}
