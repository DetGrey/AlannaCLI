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
        excludeTags("feasibility")
    }

    doFirst {
        // Allow explicit test execution (e.g. IDE right-click "Run" or --tests flag) to run feasibility tests
        if (filter.includePatterns.any { it.contains("Feasibility") } || project.hasProperty("runFeasibility")) {
            (options as? JUnitPlatformOptions)?.let {
                it.excludeTags = it.excludeTags - "feasibility"
            }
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
