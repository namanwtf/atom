package atom.xposed.hook

import android.content.Context
import atom.xposed.PowerKeyTarget
import io.github.libxposed.api.XposedInterface

/**
 * Power-key long-press target (system_server). With a target other than System default, the long press opens that
 * target instead of what the ROM would do, and is marked handled so the key-up is not treated as a short press.
 *
 *  - AOSP and most ROMs: `PhoneWindowManager.powerLongPress` (and OEM subclasses that override it).
 *  - ROMs that route the press straight to the assistant: `launchAssistAction` with the power-button invocation type.
 *  - ColorOS / HyperOS / MagicOS / One UI / OriginOS / HiOS / XOS subclasses are looked up by their known class names;
 *    anything missing is skipped silently.
 *  - Once the system has booted, the policy the window manager really uses is asked for its class, and that class and
 *    its parents are hooked too ([installLive]). That covers a skin whose class name is not in the list.
 *
 * With System default the hookers just proceed, so the hook is inert.
 */
internal object PowerKeyHooks {
    private val policyClasses = listOf(
        "com.android.server.policy.PhoneWindowManager",
        // HyperOS / MIUI
        "com.android.server.policy.BaseMiuiPhoneWindowManager",
        "com.android.server.policy.MiuiPhoneWindowManager",
        // ColorOS / OxygenOS / realme UI
        "com.android.server.policy.OplusPhoneWindowManager",
        "com.android.server.policy.PhoneWindowManagerExtImpl",
        // MagicOS / EMUI
        "com.android.server.policy.HwPhoneWindowManager",
        "com.android.server.policy.HnPhoneWindowManager",
        "com.android.server.policy.HonorPhoneWindowManager",
        // OriginOS / Funtouch OS
        "com.android.server.policy.VivoPhoneWindowManagerImpl",
        "com.android.server.policy.VivoPhoneWindowManager",
        // HiOS / XOS / itel OS
        "com.android.server.policy.TranPhoneWindowManager",
        "com.android.server.policy.TranPhoneWindowManagerImpl",
        // One UI
        "com.android.server.policy.SemPhoneWindowManager",
    )

    /** Classes hooked so far, so the boot-time pass does not hook one twice. */
    private val hookedClasses = HashSet<String>()

    @Volatile
    private var powerButtonType: Int? = null

    fun install(env: HookEnv, loader: ClassLoader) {
        powerButtonType = Reflect.staticInt("com.android.internal.app.AssistUtils", "INVOCATION_TYPE_POWER_BUTTON_LONG_PRESS", loader)
        var hooked = 0
        for (name in policyClasses) {
            val cls = env.loadClass(loader, name) ?: continue
            hooked += hookClass(env, cls)
        }
        env.logOnce("power-installed", "Power-key hooks installed: $hooked")
    }

    /**
     * After boot: the window manager's live policy object, whatever its class is called on this skin. Its class and
     * every parent up to [Object] that was not hooked by name gets the same hooks.
     */
    fun installLive(env: HookEnv) {
        val wms = Reflect.service("window") ?: return
        val policy = Reflect.get(wms, "mPolicy") ?: return
        var cls: Class<*>? = policy.javaClass
        var hooked = 0
        val names = ArrayList<String>()
        while (cls != null && cls != Any::class.java) {
            names += cls.name
            hooked += hookClass(env, cls)
            cls = cls.superclass
        }
        env.logOnce("power-live", "Live window policy ${names.joinToString(" < ")}; $hooked more power-key hooks")
    }

    private fun hookClass(env: HookEnv, cls: Class<*>): Int = synchronized(hookedClasses) {
        if (!hookedClasses.add(cls.name)) return 0
        var n = env.hookDeclared(cls, "powerLongPress", "power", LongPressHooker(env))
        powerButtonType?.let { type -> n += env.hookDeclared(cls, "launchAssistAction", "assist", AssistHooker(env, type)) }
        n
    }

    /** Consumes the long press when a target is chosen; returns true if it did. */
    private fun takeOver(env: HookEnv, policy: Any?): Boolean {
        val target = env.config.powerKeyTarget
        if (target == PowerKeyTarget.SystemDefault || policy == null) return false
        val context = Reflect.get(policy, "mContext") as? Context ?: return false
        if (!Launch.target(env, context, target)) return false
        Reflect.set(policy, "mPowerKeyHandled", true)
        env.logOnce("power-took-over", "Power long press opened $target")
        return true
    }

    private class LongPressHooker(private val env: HookEnv) : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? =
            if (takeOver(env, chain.thisObject)) null else chain.proceed()
    }

    /** Only the power-button invocation is redirected; the other assistant entry points are left alone. */
    private class AssistHooker(private val env: HookEnv, private val powerButtonType: Int) : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val args = chain.args
            val type = args.lastOrNull { it is Int } as? Int
            if (type == powerButtonType && takeOver(env, chain.thisObject)) return null
            return chain.proceed()
        }
    }
}
