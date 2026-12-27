plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.detekt)
}

dependencies {
    api(project(":core-ir"))
    api(libs.kotlin.compiler.embeddable)
    api(libs.kotlinx.serialization.json)

    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.kotlin.test.junit5)
    testFixturesRuntimeOnly(libs.junit.platform.launcher)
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
