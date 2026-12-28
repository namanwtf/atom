import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// ATOM's device-to-device link (docs/V5.md): pairing, pinned TLS and MCP-shaped calls between ATOM on a phone and ATOM
// on a computer. Plain JVM, so the phone and the computer app share it.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
