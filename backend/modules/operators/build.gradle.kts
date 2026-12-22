dependencies {
    implementation(project(":shared-kernel"))

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.spring.jdbc)
    testImplementation(libs.webauthn4j.core)
    testImplementation(libs.webauthn4j.test)
}
