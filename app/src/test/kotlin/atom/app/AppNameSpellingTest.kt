package atom.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The app is called ATOM in everything the user reads. Every module's string resources are checked; only the text
 * of <string> and <item> elements counts (names, comments and styles are code). "Pictures/Atom" is the real folder
 * name on the phone, so it stays as it is.
 */
class AppNameSpellingTest {
    private val root = File("..").canonicalFile // the repository (tests run in app/)
    private val element = Regex("""<(string|item)\b[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
    private val word = Regex("""\bAtom\b""")
    private val allowed = listOf("Pictures/Atom")

    @Test
    fun stringResourcesSpellAtomInCapitals() {
        val files = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != "third_party" && !it.name.startsWith(".") }
            .filter { it.isFile && it.extension == "xml" && it.parentFile.name.startsWith("values") }
            .filter { it.invariantSeparatorsPath.contains("/src/main/res/") }
            .toList()
        assertTrue(files.size >= 10, "string resources not found from ${root.absolutePath}")
        val bad = files.flatMap { f ->
            element.findAll(f.readText()).mapNotNull { m ->
                val text = allowed.fold(m.groupValues[2]) { t, a -> t.replace(a, "") }
                if (word.containsMatchIn(text)) "${f.invariantSeparatorsPath}: ${m.value.take(120)}" else null
            }.toList()
        }
        assertTrue(bad.isEmpty(), "Write ATOM in capitals:\n" + bad.joinToString("\n"))
    }

    @Test
    fun heyAtomListeningStateSaysAtomInCapitals() {
        val strings = File(root, "app/src/main/res/values/strings.xml").readText()
        assertTrue("""<string name="voice_state_listening">Listening for \"Hey ATOM\"</string>""" in strings)
    }

    /**
     * Sentences in code (permission reasons, errors and notes the user may read) say ATOM too. Only text inside one-line
     * string literals counts, and only where "Atom" starts a phrase ("Atom reads", "Atom's page"); names such as
     * the virtual display's "Atom background" are code.
     */
    @Test
    fun sentencesInCodeSpellAtomInCapitals() {
        val literal = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
        val prose = Regex("""\bAtom('s)? [a-z]""")
        val names = listOf("Atom background")
        val files = root.walkTopDown()
            .onEnter { it.name != "build" && it.name != "third_party" && !it.name.startsWith(".") }
            .filter { it.isFile && it.extension == "kt" && it.invariantSeparatorsPath.contains("/src/main/") }
            .toList()
        assertTrue(files.size >= 100, "sources not found from ${root.absolutePath}")
        val bad = files.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, line) ->
                val t = line.trim()
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) emptyList()
                else literal.findAll(line).map { it.value }
                    .filter { lit -> prose.containsMatchIn(names.fold(lit) { s, n -> s.replace(n, "") }) }
                    .map { "${f.invariantSeparatorsPath}:${i + 1}: ${it.take(100)}" }.toList()
            }
        }
        assertTrue(bad.isEmpty(), "Write ATOM in capitals:\n" + bad.joinToString("\n"))
    }
}
