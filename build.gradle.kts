plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

allprojects {
    version = "0.6.1"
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

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(17)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}
