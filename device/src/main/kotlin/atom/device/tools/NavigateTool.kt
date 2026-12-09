package atom.device.tools

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import atom.core.tool.ActionOutcome
import atom.core.tool.Risk
import atom.core.tool.Tool
import atom.core.tool.ToolResult
import atom.core.tool.optString
import atom.core.tool.schema
import atom.core.tool.string
import atom.device.Accessibility
import atom.device.messaging.MapLinks
import atom.device.screen.UiController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * navigate: directions to a place in one step. With Google Maps installed, turn-by-turn starts straight away (transit
 * opens its directions with public transport chosen); otherwise the phone's maps app opens on the place.
 */
internal class NavigateTool(context: Context) {
    private val app = context.applicationContext

    fun all(): List<Tool> = listOf(UiTools.ScreenTool(navigate()))

    private fun navigate() = SimpleTool(
        name = "navigate",
        description = "Start directions to a place the user asked to go to, in one step: with Google Maps, turn-by-turn " +
            "navigation starts at once. Use it for \"take me to\", \"navigate to\", \"directions to\"; not to look a place up.",
        risk = Risk.Act,
        parameters = schema {
            string("to", "The destination as the user said it: an address, a place name, \"home\" or \"work\".", required = true)
            string("mode", "drive (default), walk, bike, two_wheeler or transit.", enum = MapLinks.Mode.entries.map { it.id })
        },
        usesPhoneUi = true,
    ) { args, _ ->
        val to = args.string("to").trim()
        if (to.isEmpty()) return@SimpleTool ToolResult.error("Give to: where to go.")
        val mode = MapLinks.mode(args.optString("mode"))
            ?: return@SimpleTool ToolResult.error("mode must be drive, walk, bike, two_wheeler or transit.")
        val google = installed(MapLinks.GOOGLE_MAPS)
        val intent = (if (google) Intent(Intent.ACTION_VIEW, Uri.parse(MapLinks.googleMaps(to, mode))).setPackage(MapLinks.GOOGLE_MAPS)
        else Intent(Intent.ACTION_VIEW, Uri.parse(MapLinks.geo(to)))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pkg = intent.`package` ?: app.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName?.takeIf { it != "android" }
        try {
            withContext(Dispatchers.Main) { (Accessibility.service ?: app).startActivity(intent) }
        } catch (e: ActivityNotFoundException) {
            return@SimpleTool ToolResult.error("No maps app on the phone opens directions. Ask the user to install one (Google Maps works best).")
        } catch (e: Exception) {
            return@SimpleTool ToolResult.error("Android would not open the maps app: ${e.message}")
        }
        val what = when {
            google && mode.navigation != null -> "Started ${mode.label} navigation to \"$to\" in Google Maps"
            google -> "Opened Google Maps directions to \"$to\" ${mode.label}; the user picks a route there"
            else -> "Opened the maps app on \"$to\"; tap Directions there to start (only Google Maps starts navigation by itself)"
        }
        val svc = Accessibility.service
            ?: return@SimpleTool ToolResult("Outcome: submitted, unconfirmed. $what; the screen could not be checked.", outcome = ActionOutcome.Unconfirmed)
        UiController.outcome(svc, "$what. If Maps asks which place is meant, read_screen and pick the one the user means", pkg)
    }

    private fun installed(pkg: String): Boolean = try {
        app.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }
}
