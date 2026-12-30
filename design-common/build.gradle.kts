plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.detekt)
}

dependencies {
    implementation(project(":core-ir"))

    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.junit.jupiter)
}
