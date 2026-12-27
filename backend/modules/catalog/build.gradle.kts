plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(project(":shared-kernel"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.jackson.module.kotlin)
    implementation(libs.caffeine)
    implementation(libs.nimbus.jose.jwt)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.spring.jdbc)
    testImplementation(libs.bouncycastle)
    testImplementation(libs.bouncycastle.pkix)

    testFixturesImplementation(libs.nimbus.jose.jwt)
}
