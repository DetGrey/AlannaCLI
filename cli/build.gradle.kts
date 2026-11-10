plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

application {
    mainClass.set("alanna.cli.MainKt")
}

dependencies {
    implementation(project(":core-ir"))
    implementation(project(":compose"))
    implementation(project(":figma"))
    implementation(libs.clikt)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
}
