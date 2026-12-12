plugins {
    kotlin("jvm")
    application
    `java-library`
}

kotlin {
    jvmToolchain(21)
}

application {
    applicationName = "paraweave"
    mainClass.set("dev.foxr.paraweave2.ConsoleKt")
}

base {
    archivesName.set("paraweave-engine")
}

dependencies {
    testImplementation(kotlin("test-junit5"))
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    manifest.attributes["Implementation-Version"] = project.version.toString()
}
