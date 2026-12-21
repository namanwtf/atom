plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// The on-device AI pack's interface: a fingerprint of everything the pack is built from (its own code and models, the
// engines, llama.cpp's pinned commit, the core types it calls, the library versions). The app and the pack carry the
// same value, so after an app update the pack the user already has stays in use unless one of these changed; only
// then is a new pack needed (see app/src/main/kotlin/atom/app/ondevice/OnDevicePack.kt). Without git (no pinned
// llama.cpp commit to read) the fingerprint falls back to the exact app version, the old one-pack-per-version rule.
val packInterface: String by extra(
    run {
        val inputs = listOf(
            "ondevice-pack/build.gradle.kts", "ondevice-pack/src",
            "engine/litert/build.gradle.kts", "engine/litert/consumer-rules.pro", "engine/litert/src",
            "engine/llamacpp/build.gradle.kts", "engine/llamacpp/consumer-rules.pro", "engine/llamacpp/src",
            "core/src/main/kotlin/atom/core/llm", "core/src/main/kotlin/atom/core/ondevice",
            "gradle/libs.versions.toml",
        )
        val md = java.security.MessageDigest.getInstance("SHA-256")
        inputs.flatMap { path ->
            val f = file(path)
            if (f.isDirectory) f.walkTopDown().filter { it.isFile }.toList() else listOf(f)
        }.sortedBy { it.relativeTo(rootDir).invariantSeparatorsPath }.forEach { f ->
            md.update(f.relativeTo(rootDir).invariantSeparatorsPath.toByteArray())
            md.update(0)
            md.update(f.readBytes())
            md.update(0)
        }
        val llama = providers.exec {
            commandLine("git", "rev-parse", "HEAD:engine/llamacpp/third_party/llama.cpp")
            isIgnoreExitValue = true
        }
        val pinned = if (llama.result.get().exitValue == 0) llama.standardOutput.asText.get().trim() else ""
        if (pinned.matches(Regex("[0-9a-f]{40}"))) {
            md.update(pinned.toByteArray())
            "1-" + md.digest().joinToString("") { "%02x".format(it) }.take(32)
        } else {
            val code = Regex("""(?m)^\s*versionCode = (\d+)\s*$""").find(file("app/build.gradle.kts").readText())?.groupValues?.get(1)
            "exact-${code ?: "0"}"
        }
    },
)
