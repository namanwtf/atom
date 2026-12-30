package atom.device.tools

import atom.core.llm.ToolSpec
import atom.core.tool.ApprovalRequest
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolContext
import atom.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject

/**
 * Marks a tool that asks the user itself with a plain-English preview before changing protected state (root and
 * Shizuku changes). A runtime that wraps Act tools in an extra confirmation can skip these.
 */
interface ConfirmsItself

internal open class SimpleTool(
    name: String,
    description: String,
    override val risk: Risk,
    parameters: JsonObject,
    override val usesPhoneUi: Boolean = false,
    /** Per call, when only some calls drive the phone UI (see [Tool.usesPhoneUiFor]); null: [usesPhoneUi]. */
    private val phoneUiFor: ((JsonObject) -> Boolean)? = null,
    /** Per call, when some calls ask first (see [Tool.riskFor]) and what they show; null: [risk], default prompt. */
    private val guard: ((JsonObject) -> ApprovalRequest?)? = null,
    /** Longer than the run's usual tool time limit, for a tool that waits by design; null: the run's limit. */
    override val timeoutMs: Long? = null,
    /** Per call, an error for the model in place of asking the user (see [Tool.refuseBeforeApproval]); null: never. */
    private val refuse: (suspend (JsonObject) -> String?)? = null,
    private val body: suspend (JsonObject, ToolContext) -> ToolResult,
) : Tool {
    override val spec = ToolSpec(name, description, parameters)

    override fun usesPhoneUiFor(args: JsonObject): Boolean = phoneUiFor?.invoke(args) ?: usesPhoneUi

    override fun riskFor(args: JsonObject): Risk {
        val g = guard ?: return risk
        return if (runCatching { g(args) }.getOrNull() != null) Risk.Sensitive else risk
    }

    override fun approvalRequest(args: JsonObject): ApprovalRequest? = guard?.let { g -> runCatching { g(args) }.getOrNull() }

    override suspend fun refuseBeforeApproval(args: JsonObject): String? = refuse?.invoke(args)

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult = body(args, ctx)
}

internal class SelfConfirmingTool(
    name: String,
    description: String,
    parameters: JsonObject,
    body: suspend (JsonObject, ToolContext) -> ToolResult,
) : SimpleTool(name, description, Risk.Act, parameters, false, null, null, null, null, body), ConfirmsItself

internal fun capText(s: String, max: Int): String =
    if (s.length <= max) s else s.take(max) + "\n… [${s.length - max} more chars cut]"

/** Asks with [preview]; a no becomes the standard declined result. */
internal suspend fun ToolContext.approve(preview: String): ToolResult? =
    if (confirm(preview)) null else ToolResult.error("The user declined: $preview Do not retry; ask what they want instead.")
