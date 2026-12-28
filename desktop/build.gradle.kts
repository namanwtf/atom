import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// ATOM on a computer (docs/V5.md, step 3). For now a command-line tool: pair a phone by its QR code and use the
// phone's tools; the window app grows from here.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

application {
    mainClass.set("atom.desktop.MainKt")
    applicationName = "atom-desktop"
}

dependencies {
    implementation(project(":linked"))
    implementation(project(":llm:cloud"))
    implementation(libs.zxing.core)
    implementation(libs.bouncycastle.pkix)
    implementation(libs.jmdns)
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
