plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.detekt)
    application
}

application {
    applicationName = "alanna"
    mainClass.set("alanna.cli.MainKt")
    // Start-up options for a short-lived CLI (NFR-01/NFR-02). Most cold time is JVM class loading and
    // JIT warm-up, not validation work. The C1 compiler and the serial collector start faster
    // (one measured screen: 5.1 s -> 3.6 s wall time), and warm --watch runs measured the same.
    applicationDefaultJvmArgs = listOf("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC")
}

distributions {
    main {
        contents {
            from(rootProject.file("LICENSE"))
            from(rootProject.file("NOTICE"))
        }
    }
}

tasks.named<JavaExec>("run") {
    jvmArgs("-Dfile.encoding=UTF-8")
}

val generateVersionFile = tasks.register("generateVersionFile") {
    val projectVersion = project.version.toString()
    val outputDir = layout.buildDirectory.dir("generated/version")
    inputs.property("version", projectVersion)
    outputs.dir(outputDir)

    doLast {
        val file = outputDir.get().file("alanna-version.txt").asFile
        file.parentFile.mkdirs()
        file.writeText(projectVersion)
    }
}

sourceSets {
    main {
        resources.srcDir(generateVersionFile)
    }
}

dependencies {
    implementation(project(":core-ir"))
    implementation(project(":design-common"))
    implementation(project(":compose"))
    implementation(project(":figma"))
    implementation(project(":penpot"))
    implementation(project(":diff"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.clikt)
    implementation(libs.ktor.client.core)
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.ktor.client.mock)
    testImplementation(testFixtures(project(":compose")))
}

tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags("golden-determinism")
        if (!providers.gradleProperty("runBenchmark").isPresent) {
            excludeTags("benchmark")
        }
    }
}

tasks.register<Test>("goldenDeterminismTest") {
    description = "Runs 100 CLI validations against the same Golden Test Suite inputs"
    group = "verification"
    val testSource = sourceSets["test"]
    testClassesDirs = testSource.output.classesDirs
    classpath = testSource.runtimeClasspath
    dependsOn(tasks.named("testClasses"))
    shouldRunAfter(tasks.named("test"))
    useJUnitPlatform { includeTags("golden-determinism") }
}

tasks.register<Test>("benchmarkTest") {
    description = "Runs cached and cold pipeline latency benchmark tests"
    group = "verification"
    val testTask = tasks.named<Test>("test")
    testClassesDirs = testTask.get().testClassesDirs
    classpath = testTask.get().classpath
    useJUnitPlatform {
        includeTags("benchmark")
    }
    testLogging {
        showStandardStreams = true
    }
}
