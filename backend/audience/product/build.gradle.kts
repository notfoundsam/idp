dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:federation"))
    implementation(project(":modules:tenancy"))
    compileOnly(libs.spring.web)
}
