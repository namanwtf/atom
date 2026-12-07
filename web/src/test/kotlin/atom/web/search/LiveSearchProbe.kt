package atom.web.search

import atom.web.net.Http
import atom.web.net.HttpSpec
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test

/**
 * Not a regular test: asks the real search sites, once per source and identity, and writes what came back to
 * build/live-search.txt. It runs only with ATOM_LIVE_SEARCH=1 (a CI step sets it); everywhere else it does nothing,
 * so unit tests never touch the network.
 */
class LiveSearchProbe {
    @Test
    fun probe() {
        if (System.getenv("ATOM_LIVE_SEARCH") != "1") return
        val out = StringBuilder()
        val queries = listOf("weather in delhi", "kotlin coroutines tutorial", "honor magic 7 pro price")
        val identities = listOf(
            "app" to Http.USER_AGENT,
            "desktop" to DESKTOP,
            "mobile" to MOBILE,
        )
        runBlocking {
            for (source in KeylessSources.http) {
                for ((who, agent) in identities) {
                    for (query in queries) {
                        val base = source.request(query, 8, "en")
                        val spec = HttpSpec(base.method, base.url, base.headers + ("User-Agent" to agent), base.body, contentType = base.contentType)
                        val line = runCatching {
                            val r = Http.execute(spec, Http.quickClient, maxBytes = 2 * 1024 * 1024)
                            val parsed = if (r.ok) runCatching { source.parse(r.text) }.getOrElse { null } else null
                            val verdict = when {
                                !r.ok -> "HTTP ${r.code}"
                                parsed == null -> "not a results page"
                                parsed.isEmpty() -> "0 results"
                                else -> "${parsed.size} results"
                            }
                            "$verdict, ${r.body.size} bytes, final ${WebServices.host(r.finalUrl)}"
                        }.getOrElse { e -> "error ${e.javaClass.simpleName}: ${e.message?.take(80)}" }
                        out.append(String.format("%-16s %-8s %-28s %s%n", source.name, who, query, line))
                    }
                }
            }
            for (query in queries) {
                val line = runCatching {
                    val r = Http.execute(
                        HttpSpec("GET", KeylessSources.wikipediaUrl(query, 5, "en"), mapOf("User-Agent" to "AtomAgent/1.0 (Android on-device assistant; bot)")),
                        Http.quickClient,
                    )
                    if (r.ok) "${SearchParsers.wikipedia(r.text, "en").size} results" else "HTTP ${r.code}"
                }.getOrElse { e -> "error ${e.javaClass.simpleName}" }
                out.append(String.format("%-16s %-8s %-28s %s%n", "Wikipedia", "app", query, line))
            }
        }
        File("build/live-search.txt").apply { parentFile?.mkdirs() }.writeText(out.toString())
        println(out)
    }

    private companion object {
        const val DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val MOBILE = "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
