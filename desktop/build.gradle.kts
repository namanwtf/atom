import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// ATOM on a computer (docs/V5.md, step 3): a window (Compose for Desktop) and a command-line tool. Pair a phone by
// its QR code, chat with ATOM using the phone's tools, or serve them to other AI apps over MCP. One zip for Linux,
// macOS (Apple and Intel chips) and Windows: the drawing library's native part for each is included.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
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
    implementation(libs.compose.desktop.common)
    implementation(libs.compose.desktop.material3)
    implementation(libs.kotlinx.coroutines.swing)
    runtimeOnly(libs.compose.desktop.linux.x64)
    runtimeOnly(libs.compose.desktop.macos.arm64)
    runtimeOnly(libs.compose.desktop.macos.x64)
    runtimeOnly(libs.compose.desktop.windows.x64)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Two Compose artifacts are published under the same jar file name; the start script names it once, so one copy
// is enough in lib/.
tasks.named<Zip>("distZip") { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.named<Tar>("distTar") { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
tasks.named<Sync>("installDist") { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }

// The window test prints its pictures (WindowRenderTest).
tasks.named<Test>("test") { testLogging { showStandardStreams = true } }
