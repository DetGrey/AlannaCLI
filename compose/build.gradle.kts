plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":core-ir"))
    implementation(libs.kotlin.compiler.embeddable)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        if (!providers.gradleProperty("runFeasibility").isPresent) {
            excludeTags("feasibility")
        }
    }
}

tasks.register<Test>("feasibilityTest") {
    description = "Runs multi-file feasibility and latency benchmark tests"
    group = "verification"
    val testTask = tasks.named<Test>("test")
    testClassesDirs = testTask.get().testClassesDirs
    classpath = testTask.get().classpath
    useJUnitPlatform {
        includeTags("feasibility")
    }
}
