dependencies {
    implementation(project(":shared-kernel"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.bouncycastle)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.slf4j.api)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.spring.jdbc)
    testImplementation(libs.webauthn4j.core)
    testImplementation(libs.webauthn4j.test)
}
