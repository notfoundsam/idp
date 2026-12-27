dependencies {
    implementation(project(":shared-kernel"))
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.jackson.module.kotlin)

    testImplementation(testFixtures(project(":shared-kernel")))
    testImplementation(libs.spring.jdbc)
    testImplementation(libs.bouncycastle)
    testImplementation(libs.bouncycastle.pkix)
}
