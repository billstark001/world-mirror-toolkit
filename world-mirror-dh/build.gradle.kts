plugins { `java-library` }

dependencies {
    implementation(project(":world-mirror-core"))
    implementation(project(":world-mirror-anvil"))
    implementation(libs.jacksonDatabind)
    implementation(libs.sqliteJdbc)
    implementation(libs.zstdJni)
    implementation(libs.lz4)
    implementation(libs.xz)
    testImplementation(platform(libs.junitBom))
    testImplementation(libs.junitJupiter)
}

tasks.test { useJUnitPlatform() }
