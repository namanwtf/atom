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
    implementation(libs.miuix.ui.desktop)
    implementation(libs.miuix.preference.desktop)
    implementation(libs.haze.jvm)
    implementation(libs.haze.blur.jvm)
    implementation(libs.jna)
    implementation(libs.kotlinx.coroutines.swing)
    // ATOM Live: the system's own screen readers (macOS accessibility, the window in front on Windows) and the
    // global shortcut, Esc and clicks while ATOM guides or works.
    implementation(libs.jna.platform)
    implementation(libs.jnativehook)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Compose for Desktop publishes small redirect jars (org.jetbrains.compose.*) under the same file names as the
// androidx jars that hold the classes, and lib/ is one flat folder. Keep the real jar and leave the redirect out;
// two real jars with one name stop the build instead of losing one of them.
distributions.named("main") {
    // A local value, not a script property: the configuration cache cannot keep references to the script.
    val runtimeJars: FileCollection = configurations.runtimeClasspath.get()
    contents {
        eachFile {
            val same = runtimeJars.files.filter { it.name == file.name }
            if (same.size > 1 && file != same.maxBy { it.length() }) {
                check(file.length() < 64 * 1024) { "${file.name}: two different jars have this name" }
                exclude()
            }
        }
    }
}

// ATOM's brand fonts (Inter, Cormorant Garamond, Roboto Mono): the phone app's own files, with their licence, inside
// the jar (BrandFonts.kt reads them from atom/desktop/fonts). One copy in the repository, nothing fetched at run time.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("ui/src/main/res/font")) {
        include("inter.ttf", "cormorant_garamond.ttf", "roboto_mono.ttf")
        into("atom/desktop/fonts")
    }
    from(rootProject.file("licenses/OFL-1.1.txt")) { into("atom/desktop/fonts") }
}

// The window test prints its pictures (WindowRenderTest).
tasks.named<Test>("test") { testLogging { showStandardStreams = true } }
