package atom.app.link

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.namanwtf.cosmos.ICosmosProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The connection to Engram's Cosmos Link service. Engram is found by its package and must carry Engram's release key
 * (spec section 4.3: the caller checks the provider too), and ATOM binds that exact component, so no other app can stand
 * in for it. It binds when a tool needs it and lets go after a minute without calls (section 6); nothing polls.
 */
internal object EngramClient {
    private const val BIND_MS = 5_000L
    private const val CALL_MS = 20_000L
    private const val IDLE_MS = 60_000L
    private const val APPROVAL_MS = 120_000L

    /** The longest wait for one retry after Engram said `busy`: short while the person waits, longer in the background. */
    private const val ASK_RETRY_MAX_MS = 3_000L
    private const val QUIET_RETRY_MAX_MS = 15_000L

    private val main = Handler(Looper.getMainLooper())
    private val lock = Mutex()
    @Volatile private var provider: ICosmosProvider? = null
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var appContext: Context? = null
    private var nextId = 1
    private val release = Runnable { unbind() }

    /** Engram's Link service, or null when Engram is not installed or is not the real Engram (another key). */
    fun find(context: Context): ComponentName? {
        val pm = context.packageManager
        val engram = EngramMemory.pkg(context)
        val intent = Intent(EngramMemory.ACTION_LINK).setPackage(engram)
        val service = runCatching { pm.queryIntentServices(intent, 0) }.getOrNull()?.firstOrNull()?.serviceInfo ?: return null
        val cert = LinkCallers.certificate(pm, service.packageName) ?: return null
        if (LinkCallers.pins(context)[engram]?.contains(cert) != true) return null
        return ComponentName(service.packageName, service.name)
    }

    /**
     * Sends one request built by [build] (given the request id) and reads the answer. When Engram asks for the person's
     * OK first, they are shown Engram's own approval screen and the request is sent once more if they allow it.
     */
    suspend fun ask(context: Context, build: (Int) -> String): EngramMemory.Reply {
        var reply = send(context, build)
        val wait = (reply as? EngramMemory.Reply.Failed)?.let { EngramMemory.retryWait(it, ASK_RETRY_MAX_MS) }
        if (wait != null) {
            delay(wait)
            reply = send(context, build)
        }
        if (reply is EngramMemory.Reply.Failed && reply.code == -32003 && reply.approveAction != null) {
            val allowed = EngramApproveActivity.ask(context, reply.approveAction, reply.dataClass, APPROVAL_MS)
            if (allowed) reply = send(context, build)
        }
        return reply
    }

    /**
     * One call made in the background (the profile, a finished task's note): never opens Engram's approval screen,
     * since the person is not waiting on it. A call Engram has not approved yet simply does not happen.
     */
    suspend fun askQuietly(context: Context, build: (Int) -> String): EngramMemory.Reply {
        var reply = send(context, build)
        val wait = (reply as? EngramMemory.Reply.Failed)?.let { EngramMemory.retryWait(it, QUIET_RETRY_MAX_MS) }
        if (wait != null) {
            delay(wait)
            reply = send(context, build)
        }
        return reply
    }

    private suspend fun send(context: Context, build: (Int) -> String): EngramMemory.Reply {
        // Never while ATOM is serving a request from Engram: no Engram, ATOM, Engram circles.
        if (!LinkServing.mayCallOut(kotlinx.coroutines.currentCoroutineContext())) {
            return EngramMemory.Reply.Failed(-32002, "not_allowed", "ATOM does not call Engram back while it answers Engram.", null, null)
        }
        val raw = lock.withLock {
            main.removeCallbacks(release)
            try {
                val p = provider ?: bind(context) ?: return EngramMemory.Reply.Failed(-32010, "not_available", "Engram is not installed, or could not be reached.", null, null)
                val request = build(nextId++)
                coroutineScope {
                    val call = async(Dispatchers.IO) { runCatching { p.call(request) }.getOrNull() }
                    withTimeoutOrNull(CALL_MS) { call.await() }
                }.also { if (it == null) unbind() }
            } finally {
                main.postDelayed(release, IDLE_MS)
            }
        }
        return EngramMemory.reply(raw)
    }

    private suspend fun bind(context: Context): ICosmosProvider? {
        val component = find(context) ?: return null
        val app = context.applicationContext
        appContext = app
        return withTimeoutOrNull(BIND_MS) {
            suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        val p = ICosmosProvider.Stub.asInterface(binder)
                        provider = p
                        if (cont.isActive) cont.resume(p)
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        provider = null
                    }

                    override fun onBindingDied(name: ComponentName) {
                        unbind()
                    }

                    override fun onNullBinding(name: ComponentName) {
                        unbind()
                        if (cont.isActive) cont.resume(null)
                    }
                }
                connection = conn
                val bound = runCatching { app.bindService(Intent().setComponent(component), conn, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                if (!bound) {
                    unbind(app)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }.also { if (it == null) unbind(app) }
    }

    private fun unbind(app: Context? = appContext) {
        val conn = connection
        connection = null
        provider = null
        if (conn != null && app != null) runCatching { app.unbindService(conn) }
    }
}
