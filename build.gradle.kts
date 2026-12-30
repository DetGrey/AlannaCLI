import dev.detekt.gradle.extensions.DetektExtension

plugins {
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

allprojects {
    version = "0.10.0"
}

subprojects {
    // Common configuration when the Kotlin JVM plugin is active in the module
    plugins.withId("org.jetbrains.kotlin.jvm") {
        // Uses local JDK 21 for compilation (cross-compilation), but forces
        // Java 17 bytecode (jvmTarget = 17 / release = 17) for 100% compatibility with JVM 17.
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
            jvmToolchain(21)
        }

        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
            compilerOptions {
                jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
                freeCompilerArgs.add("-Xjsr305=strict")
            }
        }
    }

    // Code size and complexity checks. `detektMain` checks production code and fails on findings
    // that are not in config/detekt/<module>-main.xml.
    plugins.withId("dev.detekt") {
        extensions.configure<DetektExtension> {
            buildUponDefaultConfig.set(false)
            config.setFrom(rootProject.file("config/detekt/detekt.yml"))
            baseline.set(rootProject.file("config/detekt/${project.name}.xml"))
        }
        // The plain `detekt` task has no type resolution and also checks tests, so `check` uses `detektMain`.
        tasks.named("detekt") { enabled = false }
        tasks.named("check") { dependsOn("detektMain") }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(17)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}
