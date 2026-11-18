plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass.set("alanna.cli.MainKt")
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
    implementation(project(":compose"))
    implementation(project(":figma"))
    implementation(libs.clikt)
    implementation(libs.ktor.client.core)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
}
