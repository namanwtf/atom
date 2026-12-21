package atom.general.update

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The pack interface fingerprint (root build file) covers the pack's code, the engines and the core packages
 * atom.core.llm and atom.core.ondevice. A kept pack is safe only while the pack and the engines call no other part of
 * the app, so this fails as soon as they reference anything else of ATOM's.
 */
class PackInterfaceInputsTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
    private val allowed = listOf("atom.core.llm.", "atom.core.ondevice.", "atom.engine.", "atom.ondevice.")

    @Test fun thePackCallsOnlyWhatItsFingerprintCovers() {
        val sources = listOf("ondevice-pack/src", "engine/litert/src", "engine/llamacpp/src")
            .map { File(root, it) }
            .onEach { assertTrue(it.isDirectory, "missing $it") }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
        assertTrue(sources.isNotEmpty())
        val reference = Regex("""\batom\.[a-z]+\.[A-Za-z_.]+""")
        val outside = sources.flatMap { f ->
            reference.findAll(f.readText()).map { it.value }
                .filter { ref -> allowed.none { ref.startsWith(it) } && !ref.startsWith("atom.ondevice") }
                .map { "${f.relativeTo(root)}: $it" }
        }
        assertTrue(outside.isEmpty(), "the pack references parts of ATOM its fingerprint does not cover:\n" + outside.joinToString("\n"))
    }
}
