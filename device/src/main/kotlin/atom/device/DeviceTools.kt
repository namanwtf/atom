package atom.device

import android.content.Context
import atom.core.tool.Tool
import atom.device.screen.UiController
import atom.device.switches.ToolSwitch
import atom.device.switches.ToolSwitches
import atom.device.switches.gated
import atom.device.tools.DirectTools
import atom.device.tools.MessageTools
import atom.device.tools.NavigateTool
import atom.device.tools.ScreenExtraTools
import atom.device.tools.SystemTools
import atom.device.tools.UiTools

object DeviceTools {
    /**
     * The core phone-control tools: screen reading and gestures (accessibility, with root/Shizuku UI-dump fallbacks),
     * keys, panels, waiting, apps, links, sending a text or a file (send_message, send_file), calls (phone_call), directions (navigate),
     * a new contact, an email draft or a share to a named app (add_contact, compose_email, share_to_app), clipboard, device status and the shell.
     * Every tool re-checks its Tool list switch on each call. Controls, god-mode and undo come from
     * [atom.device.feature.DeviceFeature.tools].
     */
    fun create(context: Context, shell: ShellExecutor): List<Tool> {
        UiController.shell = shell
        Accessibility.remember(context)
        ToolSwitches.init(context)
        atom.device.apps.AppRules.init(context)
        val system = SystemTools(context, shell).all()
        val shellTool = system.filter { it.spec.name == "shell" }.map { it.gated(ToolSwitch.TerminalFiles) }
        val rest = system.filter { it.spec.name != "shell" }
        return gate(UiTools(context).all() + atom.device.tools.GuideTool.create() + ScreenExtraTools(context).all() + MessageTools(context).all() + NavigateTool(context).all() + DirectTools(context).all() + atom.device.tools.AppRuleTool(context).all() + rest) + shellTool
    }

    private fun gate(tools: List<Tool>): List<Tool> = tools.map { it.gated(ToolSwitch.DeviceDirect) }

    /**
     * The same tools as [create], for listing only (names and gates, e.g. for the Tool list): no shell is set up
     * or probed, and running one fails.
     */
    fun listing(context: Context): List<Tool> {
        val system = SystemTools(context, InertShell).all()
        val shellTool = system.filter { it.spec.name == "shell" }.map { it.gated(ToolSwitch.TerminalFiles) }
        val rest = system.filter { it.spec.name != "shell" }
        return gate(UiTools(context).all() + atom.device.tools.GuideTool.create() + ScreenExtraTools(context).all() + MessageTools(context).all() + NavigateTool(context).all() + DirectTools(context).all() + atom.device.tools.AppRuleTool(context).all() + rest) + shellTool
    }

    private object InertShell : ShellExecutor {
        override val tier: ShellTier = ShellTier.App
        override suspend fun run(command: String, timeoutMs: Long): ShellResult = ShellResult(1, "", "Listing only")
    }
}
