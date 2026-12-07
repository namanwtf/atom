package atom.web.search

import atom.web.net.HttpResult
import atom.web.net.HttpSpec
import kotlinx.coroutines.CancellationException
import java.net.URLEncoder
import java.util.Locale

/** Renders a page in the app's off-screen agent browser and returns its HTML, or null when it could not. */
fun interface PageRenderer {
    suspend fun html(url: String, timeoutMs: Long): String?
}

/** One keyless results page: how to ask for it, and a strict parser (null = not a results page, e.g. a bot check). */
internal class KeylessSource(
    val name: String,
    val request: (query: String, count: Int, lang: String) -> HttpSpec,
    val parse: (html: String) -> List<SearchResult>?,
)

internal object KeylessSources {
    private fun q(query: String) = URLEncoder.encode(query, "UTF-8")

    private fun headers(lang: String) = mapOf("Accept" to "text/html,application/xhtml+xml", "Accept-Language" to "$lang,en;q=0.8")

    /**
     * A desktop browser's identity. Measured on live requests (LiveSearchProbe): Bing answers ATOM's own identity and a
     * phone browser's with a page without results, and DuckDuckGo shows phone browsers a bot check; both give full
     * results to this one. DuckDuckGo's two direct requests keep ATOM's own identity, which they answer (Lite shows
     * this one a bot check).
     */
    const val DESKTOP_BROWSER =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    val duckDuckGo = KeylessSource(
        "DuckDuckGo",
        { query, _, lang ->
            HttpSpec("POST", "https://html.duckduckgo.com/html/", headers(lang), "q=" + q(query) + "&kl=", contentType = "application/x-www-form-urlencoded")
        },
        { html -> if (SearchParsers.isDuckDuckGoChallenge(html)) null else SearchParsers.duckDuckGo(html) },
    )

    val duckDuckGoLite = KeylessSource(
        "DuckDuckGo Lite",
        { query, _, lang ->
            HttpSpec("POST", "https://lite.duckduckgo.com/lite/", headers(lang), "q=" + q(query) + "&kl=", contentType = "application/x-www-form-urlencoded")
        },
        SearchParsers::duckDuckGoLite,
    )

    val bing = KeylessSource(
        "Bing",
        { query, count, lang -> HttpSpec("GET", bingUrl(query, count), headers(lang) + ("User-Agent" to DESKTOP_BROWSER)) },
        SearchParsers::bing,
    )

    val mojeek = KeylessSource(
        "Mojeek",
        { query, _, lang -> HttpSpec("GET", "https://www.mojeek.com/search?q=" + q(query), headers(lang)) },
        SearchParsers::mojeek,
    )

    /** For Settings: every service the built-in search may contact, in the order it tries them. */
    const val CONTACTED =
        "The built-in search may contact, in turn: DuckDuckGo (html.duckduckgo.com, lite.duckduckgo.com), Bing " +
            "(www.bing.com), Mojeek (www.mojeek.com) and Wikipedia. If none of them answers, it opens Bing's or " +
            "DuckDuckGo's results page in a separate private browser profile that is wiped after each search and never " +
            "shares the agent browser's logins."

    /** Tried in this order, one request each; the first with results wins. */
    val http: List<KeylessSource> = listOf(duckDuckGo, duckDuckGoLite, bing, mojeek)

    fun bingUrl(query: String, count: Int) = "https://www.bing.com/search?q=" + q(query) + "&count=" + count.coerceIn(1, 20)

    /** Pages the agent browser loads, in order, when no direct request got results. */
    fun browserPages(query: String, count: Int): List<Pair<String, (String) -> List<SearchResult>?>> = listOf(
        bingUrl(query, count) to SearchParsers::bing,
        ("https://html.duckduckgo.com/html/?q=" + q(query)) to { html: String -> if (SearchParsers.isDuckDuckGoChallenge(html)) null else SearchParsers.duckDuckGo(html) },
    )

    fun wikipediaUrl(query: String, n: Int, lang: String) =
        "https://$lang.wikipedia.org/w/rest.php/v1/search/page?q=" + q(query) + "&limit=$n"
}

/**
 * The keyless built-in search. Public results pages are tried one after another with one request each (DuckDuckGo,
 * DuckDuckGo Lite, Bing, Mojeek); when none answers with results, the agent browser loads a results page off-screen
 * and the same parsers read it; Wikipedia is the last resort. The result says which source answered.
 */
internal class BuiltInSearch(
    private val fetch: suspend (HttpSpec) -> HttpResult,
    private val renderer: () -> PageRenderer?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val lang: () -> String = { Locale.getDefault().language.takeIf { it.length == 2 } ?: "en" },
) {
    suspend fun search(query: String, n: Int): SearchOutcome {
        val started = clock()
        fun elapsed() = clock() - started
        val language = lang()
        // What each source answered, in order, so an empty or failed search says why (to the agent and the user).
        val report = ArrayList<String>()
        var answeredEmpty: String? = null

        for ((i, source) in KeylessSources.http.withIndex()) {
            if (elapsed() > HTTP_BUDGET_MS) {
                report += KeylessSources.http.drop(i).joinToString(", ") { it.name } + ": skipped, out of time"
                break
            }
            val answer = ask {
                val r = fetch(source.request(query, n, language))
                if (r.ok) Answer.of(source.parse(r.text)) else Answer.Failed(httpWhy(r.code))
            }
            when (answer) {
                is Answer.Results -> {
                    if (answer.list.isNotEmpty()) return SearchOutcome(answer.list.take(n), source.name)
                    report += "${source.name}: no results"
                    answeredEmpty = answeredEmpty ?: source.name
                }
                is Answer.Failed -> report += "${source.name}: ${answer.why}"
            }
        }

        val browser = renderer()
        when {
            browser == null -> report += "the agent browser: off"
            elapsed() >= BROWSER_START_BEFORE_MS -> report += "the agent browser: skipped, out of time"
            else -> for ((url, parse) in KeylessSources.browserPages(query, n)) {
                val site = sourceName(WebServices.host(url).removePrefix("www.").substringBefore('.'))
                when (val answer = ask { Answer.of(browser.html(url, BROWSER_PAGE_TIMEOUT_MS)?.let(parse)) }) {
                    is Answer.Results -> {
                        if (answer.list.isNotEmpty()) return SearchOutcome(answer.list.take(n), "Agent browser ($site)")
                        report += "the agent browser ($site): no results"
                        answeredEmpty = answeredEmpty ?: "the agent browser"
                    }
                    is Answer.Failed -> report += "the agent browser ($site): ${answer.why}"
                }
            }
        }

        if (elapsed() < WIKIPEDIA_START_BEFORE_MS) {
            var wiki = ask { wikipedia(query, n, language) }
            if ((wiki as? Answer.Results)?.list.isNullOrEmpty() && language != "en" && elapsed() < WIKIPEDIA_START_BEFORE_MS) {
                wiki = ask { wikipedia(query, n, "en") }
            }
            when (wiki) {
                is Answer.Results -> {
                    if (wiki.list.isNotEmpty()) {
                        return SearchOutcome(
                            wiki.list,
                            "Wikipedia",
                            "General web search was unavailable (" + report.joinToString("; ") + "), so these are " +
                                "Wikipedia results. For other sites, use the browser tools (browser_open with a search URL).",
                        )
                    }
                    report += "Wikipedia: no results"
                }
                is Answer.Failed -> report += "Wikipedia: ${wiki.why}"
            }
        } else {
            report += "Wikipedia: skipped, out of time"
        }

        val tried = report.joinToString("; ")
        if (answeredEmpty != null) return SearchOutcome(emptyList(), answeredEmpty, "Tried: $tried.")
        throw WebException(
            "Built-in search is unavailable right now (tried $tried). " +
                (if (browser == null) "Try the browser (browser_open https://www.bing.com/search?q=...) or s" else "S") +
                "et a search service in Settings > Web search and reading.",
        )
    }

    private suspend fun wikipedia(query: String, n: Int, lang: String): Answer {
        val r = fetch(
            HttpSpec(
                "GET",
                KeylessSources.wikipediaUrl(query, n, lang),
                mapOf("User-Agent" to "AtomAgent/1.0 (Android on-device assistant; bot)", "Api-User-Agent" to "AtomAgent/1.0"),
            ),
        )
        return if (r.ok) Answer.of(SearchParsers.wikipedia(r.text, lang)) else Answer.Failed(httpWhy(r.code))
    }

    private fun sourceName(id: String) = when (id) {
        "bing" -> "Bing"
        "html", "duckduckgo" -> "DuckDuckGo"
        else -> id
    }

    /** What one source answered: its results (possibly none), or why it gave none. */
    private sealed interface Answer {
        data class Results(val list: List<SearchResult>) : Answer
        data class Failed(val why: String) : Answer

        companion object {
            /** A parser's null means the page was not a results page: a bot check, a consent page or a changed layout. */
            fun of(list: List<SearchResult>?): Answer = if (list == null) Failed("blocked, or not a results page") else Results(list)
        }
    }

    private fun httpWhy(code: Int) = when (code) {
        403 -> "refused (HTTP 403)"
        429 -> "too many searches (HTTP 429)"
        in 500..599 -> "server error (HTTP $code)"
        else -> "HTTP $code"
    }

    /** A failed source (network error, timeout, unreadable page) is reported and skipped; cancellation still stops the search. */
    private suspend inline fun ask(block: () -> Answer): Answer = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: java.net.UnknownHostException) {
        Answer.Failed("no connection")
    } catch (e: java.io.InterruptedIOException) {
        Answer.Failed("no answer in time")
    } catch (e: Exception) {
        Answer.Failed("network error")
    }

    companion object {
        /** No further direct request starts after this; each has its own short timeout (Http.quickClient). */
        const val HTTP_BUDGET_MS = 20_000L
        const val BROWSER_START_BEFORE_MS = 30_000L
        const val BROWSER_PAGE_TIMEOUT_MS = 10_000L
        const val WIKIPEDIA_START_BEFORE_MS = 45_000L
    }
}
