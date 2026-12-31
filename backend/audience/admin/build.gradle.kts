dependencies {
    implementation(platform(libs.spring.boot.bom))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:authentication"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:federation"))
    implementation(project(":modules:audit"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:outbound"))
    compileOnly(libs.jackson.databind)
    compileOnly(libs.spring.web)
}
