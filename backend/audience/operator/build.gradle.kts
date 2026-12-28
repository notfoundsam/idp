dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:tenancy"))
    implementation(project(":modules:operators"))
    implementation(project(":modules:catalog"))
    compileOnly(libs.jackson.databind)
    compileOnly(libs.spring.web)
    compileOnly(libs.jakarta.servlet.api)
}
