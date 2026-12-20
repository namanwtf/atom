package atom.core.agent

import atom.core.tool.PerCallRisk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject

/**
 * A request that is only a question to answer in words ("What is 2 plus 2?", "Who wrote Hamlet?"), with no sign of
 * a phone task. A small model given the phone tools often starts tapping and typing on whatever screen is open
 * instead of answering; for such a request the tools that drive the screen refuse and say to answer instead.
 *
 * The check is deliberately narrow: it starts with a question word, is short, and names nothing on the phone (no
 * action word, no app, screen, setting, "this", "my" or "I", no link). Anything else keeps every tool.
 */
object PlainQuestion {
    private const val MAX_WORDS = 20

    private val QUESTION = Regex(
        """^(?:please\s+)?(?:what|what's|whats|who|who's|whom|whose|when|where|why|how|which|is|are|was|were|does|do|did|can|could|would|should|will|explain|define|calculate|convert)\b""",
    )

    private val PHONE = Regex(
        """\b(?:open|opens|tap|click|press|type|send|text|texts|call|calls|message|messages|scroll|swipe|turn|switch|set|enable|disable|play|launch|install|uninstall|delete|remove|book|order|buy|pay|reply|share|take|record|screenshot|screen|this|that|these|those|here|it|page|site|app|apps|phone|device|my|me|i|i'm|i've|notification|notifications|battery|wifi|wi-fi|bluetooth|settings|setting|volume|brightness|alarm|timer|reminder|calendar|contact|contacts|photo|photos|picture|camera|file|files|folder|link|download|email|mail|chat|browser|search|find|show|go|start|stop|remind|schedule|save|remember|note|notes)\b""",
    )

    private val LINK = Regex("""https?://|www\.|\.\w{2,4}/""")

    /** True when [request] is only a question to answer in words. [routedGroups]: the tool groups routed for it. */
    fun matches(request: String, routedGroups: Collection<String> = emptyList()): Boolean {
        if (routedGroups.isNotEmpty()) return false
        val text = request.trim().lowercase().replace('’', '\'').replace(Regex("""\s+"""), " ")
        if (text.isEmpty() || text.split(' ').size > MAX_WORDS) return false
        if (LINK.containsMatchIn(text)) return false
        return QUESTION.containsMatchIn(text) && !PHONE.containsMatchIn(text)
    }

    /** What a screen tool says when it refuses for a plain question. */
    const val REFUSAL = "Not done: this request is a question to answer in words, so ATOM leaves the phone as it is. " +
        "Answer the question now in your reply, without using the phone."

    /** Tools a plain question may still use: reading the screen changes nothing. */
    private val ALLOWED = setOf("read_screen")

    /** [tools] with every tool that drives the screen refusing, except reading it. Specs stay the same. */
    fun guard(tools: List<Tool>): List<Tool> = tools.map { t -> if (t.usesPhoneUi && t.spec.name !in ALLOWED) refusing(t) else t }

    private fun refusing(inner: Tool): Tool = if (inner is PerCallRisk) RefusingPerCall(inner) else Refusing(inner)

    /** Never touches the phone, so it takes no phone control and its refusal is no failed phone step in the checks. */
    private open class Refusing(private val inner: Tool) : Tool by inner {
        override val usesPhoneUi: Boolean get() = false
        override fun usesPhoneUiFor(args: JsonObject): Boolean = false
        override val needsUnlockedScreen: Boolean get() = false
        override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = ToolResult.error(REFUSAL)
    }

    private class RefusingPerCall(inner: Tool) : Refusing(inner), PerCallRisk
}
