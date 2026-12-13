package atom.device.caps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Phone makers' own "start in the background" pages. On HyperOS, ColorOS, MagicOS, OriginOS, HiOS, XOS, One UI and
 * the rest, Android's battery setting is not enough: the maker's own manager stops apps it was not told to keep, and
 * with them "Hey ATOM", scheduled tasks and background results. ATOM cannot read that switch, so the row opens the
 * page and remembers that the user went there.
 *
 * [pagesFor] is pure (unit-tested); the activities are the ones these makers ship, tried in order, and only one that
 * resolves on the phone is opened.
 */
object OemBackground {
    /** A maker's skin, the words in [Build.MANUFACTURER] / [Build.BRAND] that pick it, and its pages in order. */
    data class Maker(val skin: String, val names: Set<String>, val pages: List<Page>)

    /** A settings activity: its app and class. */
    data class Page(val pkg: String, val cls: String)

    private fun c(pkg: String, cls: String) = Page(pkg, cls)

    val MAKERS: List<Maker> = listOf(
        Maker(
            "HyperOS", setOf("xiaomi", "redmi", "poco"),
            listOf(
                c("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                c("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
            ),
        ),
        Maker(
            "ColorOS", setOf("oppo", "realme", "oneplus"),
            listOf(
                c("com.oplus.battery", "com.oplus.startupapp.view.StartupAppListActivity"),
                c("com.coloros.safecenter", "com.coloros.privacypermissionsentry.PermissionTopActivity"),
                c("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                c("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                c("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                c("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            ),
        ),
        Maker(
            "MagicOS", setOf("honor"),
            listOf(
                c("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                c("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity"),
                c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ),
        ),
        Maker(
            "EMUI / HarmonyOS", setOf("huawei"),
            listOf(
                c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ),
        ),
        Maker(
            "OriginOS / Funtouch OS", setOf("vivo", "iqoo"),
            listOf(
                c("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ),
        ),
        Maker(
            "HiOS / XOS / itel OS", setOf("tecno", "infinix", "itel", "transsion"),
            listOf(
                c("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
                c("com.transsion.phonemaster", "com.cyin.himgr.applicationmanager.view.activities.AppManagerActivity"),
            ),
        ),
        Maker(
            "One UI", setOf("samsung"),
            listOf(
                c("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                c("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ),
        ),
        Maker(
            "ROG UI / ZenUI", setOf("asus"),
            listOf(c("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity")),
        ),
    )

    /** The maker whose skin this phone runs, from its manufacturer and brand; null on Pixel and other plain Android. */
    fun makerFor(manufacturer: String, brand: String): Maker? {
        val said = Regex("[a-z0-9]+").findAll("$manufacturer $brand".lowercase()).map { it.value }.toSet()
        return MAKERS.firstOrNull { m -> m.names.any { it in said } }
    }

    /** The pages to try on a phone of [manufacturer] / [brand], in order. Empty on plain Android. */
    fun pagesFor(manufacturer: String, brand: String): List<Page> = makerFor(manufacturer, brand)?.pages.orEmpty()

    /** The first of this phone's pages that opens, as an intent; null when none does. */
    fun intent(context: Context): Intent? {
        val pm = context.packageManager
        return pagesFor(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()).asSequence()
            .map { Intent().setComponent(ComponentName(it.pkg, it.cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .firstOrNull { i -> runCatching { pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY) != null }.getOrDefault(false) }
    }

    private const val PREFS = "atom_oem_background"
    private const val OPENED = "opened"

    fun opened(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OPENED, false)

    fun markOpened(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(OPENED, true).apply()
    }
}

/** The permissions-page row for [OemBackground]: shown only on phones whose maker has such a page. */
class OemBackgroundCap : Capability(
    "oem_background", "Start in the background",
    "Your phone maker's own manager stops apps it was not told to keep. Allow ATOM there so Hey ATOM, scheduled tasks and background results keep working.",
    "Phone maker setting: auto-start / background activity", CapGroup.Background, optional = true,
) {
    override fun applicable(context: Context): Boolean = OemBackground.intent(context) != null

    override fun state(context: Context): CapState {
        if (!applicable(context)) return CapState(CapStatus.Unsupported, "Not needed on this phone")
        val skin = OemBackground.makerFor(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty())?.skin ?: "your phone"
        return if (OemBackground.opened(context)) {
            CapState(CapStatus.Available, "Checked in $skin settings; open again to change it")
        } else {
            CapState(CapStatus.NotEnabled, "Allow ATOM in $skin's auto-start / background settings")
        }
    }

    // Always offered: ATOM cannot read the maker's switch, so the page stays one tap away.
    override fun action(context: Context): CapAction? {
        if (!applicable(context)) return null
        return CapAction.OpenSettings({ c ->
            OemBackground.markOpened(c)
            OemBackground.intent(c) ?: Perms.appDetails(c)
        })
    }
}
