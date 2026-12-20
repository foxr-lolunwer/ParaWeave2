import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm")
    id("org.jetbrains.intellij.platform")
}

version = "0.1.59"

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    implementation(project(":engine"))
    testImplementation("junit:junit:4.13.2")
    intellijPlatform {
        val localIde = providers.gradleProperty("paraweaveIdePath").orNull
        if (localIde == null) intellijIdeaCommunity("2025.2.4") else local(localIde)
        testFramework(TestFrameworkType.Platform)
    }
}

configurations.runtimeClasspath {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        apiVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_1)
        languageVersion.set(org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_1)
    }
}

intellijPlatform {
    pluginConfiguration {
        id = "dev.foxr.paraweave.efdf"
        name = "ParaWeave EFDF"
        version = project.version.toString()
        ideaVersion {
            sinceBuild = "252"
            untilBuild = providers.gradleProperty("paraweaveUntilBuild").orElse("262.*")
        }
    }
}
