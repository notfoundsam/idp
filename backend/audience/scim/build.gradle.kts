dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:authentication"))
    implementation(libs.jackson.databind)
    compileOnly(libs.spring.web)
}
