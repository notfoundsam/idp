dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:tenancy"))
    implementation(project(":modules:operators"))
    compileOnly(libs.spring.web)
    compileOnly(libs.jakarta.servlet.api)
}
