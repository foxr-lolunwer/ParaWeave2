plugins {
    base
    kotlin("jvm") version "2.3.21" apply false
    id("org.jetbrains.intellij.platform") version "2.19.0" apply false
}

allprojects {
    group = "dev.foxr.paraweave2"
    version = "2.13.0"
}

tasks.named("build") {
    dependsOn(":engine:build", ":jetbrains-plugin:build")
}
