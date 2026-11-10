plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":core-ir"))
    implementation(libs.kotlin.compiler.embeddable)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit.jupiter)
}
