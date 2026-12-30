plugins { application }

dependencies {
    implementation(project(":world-mirror-anvil"))
    implementation(project(":world-mirror-dh"))
    testImplementation(platform(libs.junitBom))
    testImplementation(libs.junitJupiter)
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
}

application {
    mainClass.set("dev.worldmirror.toolkit.gui.WorldMirrorToolkitGui")
}

distributions.main {
    contents {
        from(rootProject.file("LICENSE"))
        from(rootProject.file("README.md"))
        from(rootProject.file("CHANGELOG.md"))
        from(rootProject.file("docs")) { into("docs") }
    }
}
