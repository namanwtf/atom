package atom.app.linked

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import atom.app.R
import atom.app.agent.RunTools
import atom.app.graph
import atom.core.tool.Tool
import atom.device.DeviceTools
import atom.linked.Fingerprints
import atom.linked.LinkDialer
import atom.linked.LinkPeer
import atom.linked.PairingCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps this phone linked with its computers while Settings > Linked devices is on (docs/V5.md). The phone dials
 * each computer it is linked with, at the address saved at pairing, and serves what that computer may use
 * ([PhoneOffer]). A notification shows while the switch is on, with Turn off. A connection waits idle (a check every
 * [PING_MS]); a computer that is off is tried again when the network changes and at growing gaps up to [MAX_GAP_MS].
 * With the screen off, a computer that is off is tried again only when the network changes or the screen comes on
 * ([LinkRetry]): a computer left off overnight cost a connection try and a network search every 5 minutes all night.
 */
class LinkedService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loops = ConcurrentHashMap<String, Job>()
    /** Bumped when the network comes back or the service is started again: every waiting loop tries at once. */
    private val wake = MutableStateFlow(0L)
    private var network: ConnectivityManager.NetworkCallback? = null
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            wake.update { it + 1 }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel(this)
        startInForeground()
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                wake.update { it + 1 }
            }
        }
        runCatching {
            cm?.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
            network = cb
        }
        runCatching { ContextCompat.registerReceiver(this, screenOn, android.content.IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED) }
        scope.launch { LinkedStore.state(this@LinkedService).collect { s -> if (s != null) sync(s) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TURN_OFF) {
            LinkedStore.update(this) { it.copy(on = false) }
            stopSelf()
            return START_NOT_STICKY
        }
        wake.update { it + 1 }
        return START_STICKY
    }

    override fun onDestroy() {
        network?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        runCatching { unregisterReceiver(screenOn) }
        peers.values.forEach { it.close("Linked devices turned off") }
        peers.clear()
        status.value = emptyMap()
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
    }

    /** One connection loop per linked computer; loops for removed computers stop. */
    private fun sync(s: LinkedState) {
        if (!s.on || s.computers.isEmpty()) {
            stopSelf()
            return
        }
        val wanted = s.computers.associateBy { it.fingerprint }
        loops.keys.filter { it !in wanted }.forEach { fp ->
            loops.remove(fp)?.cancel()
            peers.remove(fp)?.close("removed")
            status.update { it - fp }
        }
        wanted.forEach { (fp, _) -> loops.computeIfAbsent(fp) { scope.launch { keepLinked(fp) } } }
        refreshNotification()
    }

    private suspend fun keepLinked(fp: String) {
        var gap = FIRST_GAP_MS
        while (scope.isActive) {
            val c = LinkedStore.get(this).computers.firstOrNull { it.fingerprint == fp } ?: return
            val device = c.device() ?: return
            setStatus(fp, Status.Connecting)
            val closed = CompletableDeferred<String>()
            val peer = runCatching {
                LinkDialer.connect(c.host, c.port, device, PhoneKey.get(), phoneName(this), offered(c.name)) { closed.complete(it) }
            }.onFailure { Log.i(TAG, "${c.name} not reached: ${it.message}") }.getOrNull()
            if (peer != null) {
                peers[fp] = peer
                connectedAt[fp] = System.currentTimeMillis()
                gap = FIRST_GAP_MS
                LinkedStore.update(this) { st -> st.copy(computers = st.computers.map { if (it.fingerprint == fp) it.copy(lastSeen = System.currentTimeMillis()) else it }) }
                setStatus(fp, Status.Connected)
                // Idle until it closes; a check now and then finds a computer that went away without saying so.
                while (!closed.isCompleted) {
                    withTimeoutOrNull(PING_MS) { closed.await() } ?: runCatching { withTimeoutOrNull(PING_TIMEOUT_MS) { peer.ping() } ?: peer.close("no answer") }
                        .onFailure { peer.close("no answer") }
                }
                peers.remove(fp, peer)
            } else {
                // The saved address did not answer: the computer may have a new one on this network.
                val moved = LinkedFinder.find(this, fp)?.takeIf { (h, p) -> h != c.host || p != c.port }
                if (moved != null) {
                    Log.i(TAG, "${c.name} found at a new address")
                    LinkedStore.update(this) { st -> st.copy(computers = st.computers.map { if (it.fingerprint == fp) it.copy(host = moved.first, port = moved.second) else it }) }
                    continue
                }
            }
            setStatus(fp, Status.Offline)
            val seen = wake.value
            val wait = LinkRetry.waitMs(gap, getSystemService(PowerManager::class.java)?.isInteractive != false)
            if (wait == null) wake.first { it != seen } else withTimeoutOrNull(wait) { wake.first { it != seen } }
            gap = LinkRetry.next(gap)
        }
    }

    /**
     * What [computerName] may use on this connection: gathered as a run gathers them (TaskRunner.buildTools), the
     * phone's own tools and each feature's, without those switched off in the Tool list; then only the groups allowed
     * in Settings > Linked devices, read again on every call.
     */
    private suspend fun offered(computerName: String): () -> List<Tool> {
        val shell = graph.shell()
        val features = atom.app.feature.Features.all.flatMap { f -> runCatching { f.tools(this) }.getOrDefault(emptyList()) }
        val phone = (DeviceTools.create(this, shell) + features).filterNot { it.spec.name == PhoneTaskTool.NAME } + PhoneTaskTool(this) { computerName }
        val tools = RunTools.wrap(phone.distinctBy { it.spec.name }, confirmAct = false)
        return { PhoneOffer.select(tools, LinkedStore.get(this).allowed) }
    }

    private fun setStatus(fp: String, st: Status) {
        status.update { it + (fp to st) }
        refreshNotification()
    }

    private fun refreshNotification() {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification()) }
    }

    private fun notification(): Notification {
        val s = LinkedStore.get(this)
        val connected = s.computers.filter { status.value[it.fingerprint] == Status.Connected }.map { it.name }
        val title = if (connected.isEmpty()) getString(R.string.linked_notif_waiting) else getString(R.string.linked_notif_linked, connected.joinToString(", "))
        val open = PendingIntent.getActivity(
            this, 0, atom.app.ui.MainActivity.routeIntent(this, LINKED_ROUTE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val off = PendingIntent.getService(
            this, 1, Intent(this, LinkedService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(atom.ui.R.drawable.ic_stat_atom)
            .setContentTitle(title)
            .setContentText(getString(R.string.linked_notif_text))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.linked_turn_off), off)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    enum class Status { Connecting, Connected, Offline }

    /** Starts the service again after a restart, only while Linked devices is on (enabled by [sync]). */
    class Boot : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) sync(context)
        }
    }

    companion object {
        private const val TAG = "LinkedService"
        private const val CHANNEL = "linked_devices"
        private const val NOTIFICATION_ID = 4710
        private const val ACTION_TURN_OFF = "atom.app.linked.TURN_OFF"
        const val PING_MS = 10 * 60_000L
        private const val PING_TIMEOUT_MS = 20_000L
        private const val FIRST_GAP_MS = 15_000L
        const val MAX_GAP_MS = 5 * 60_000L

        private val status = MutableStateFlow<Map<String, Status>>(emptyMap())

        /** The live connection to each linked computer, by fingerprint, and when it was made. */
        private val peers = ConcurrentHashMap<String, LinkPeer>()
        private val connectedAt = ConcurrentHashMap<String, Long>()

        /**
         * The tools of the linked computer this phone connected to last, for a task on this phone (docs/V5.md, step 5):
         * its files, opening links and files there, and its terminal, as switched on in the computer's window. Empty
         * when no computer is connected or it does not answer within [COMPUTER_TOOLS_MS]. Risky calls are asked about
         * on this phone by the computer before they run.
         */
        suspend fun computerTools(): List<atom.core.tool.Tool> {
            val peer = peers.entries.filter { !it.value.closed }.maxByOrNull { connectedAt[it.key] ?: 0L }?.value ?: return emptyList()
            return runCatching { kotlinx.coroutines.withTimeout(COMPUTER_TOOLS_MS) { peer.remoteTools("") } }
                .onFailure { Log.i(TAG, "computer tools not listed: ${it.javaClass.simpleName}") }
                .getOrDefault(emptyList())
                .filter { it.spec.name.startsWith("computer_") }
        }

        private const val COMPUTER_TOOLS_MS = 3_000L
        private const val SETUP_WAIT_MS = 25_000L

        /**
         * "Copy my AI setup": sends this phone's chosen AI, model and keys ([LinkedSetup]) to the linked computer with
         * [fingerprint], waiting a little for the connection when it was only just paired. Returns what the computer
         * says it did; throws [atom.linked.LinkException] with a plain reason otherwise.
         */
        suspend fun sendSetup(context: Context, fingerprint: String): String {
            val app = context.applicationContext
            sync(app)
            val peer = withTimeoutOrNull(SETUP_WAIT_MS) {
                var p = peers[fingerprint]
                while (p == null || p.closed) {
                    delay(300)
                    p = peers[fingerprint]
                }
                p
            } ?: throw atom.linked.LinkException(app.getString(R.string.linked_setup_not_connected))
            return peer.sendSetup(LinkedSetup.build(app))
        }

        /** Each linked computer's state, by fingerprint, for the Settings page. */
        val states: StateFlow<Map<String, Status>> = status.asStateFlow()

        /** Starts or stops the service to match the switch, and lets it start at boot only while it is on. */
        fun sync(context: Context) {
            val app = context.applicationContext
            val s = LinkedStore.get(app)
            val run = s.on && s.computers.isNotEmpty()
            runCatching {
                app.packageManager.setComponentEnabledSetting(
                    ComponentName(app, Boot::class.java),
                    if (run) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            if (run) {
                runCatching { ContextCompat.startForegroundService(app, Intent(app, LinkedService::class.java)) }
                    .onFailure { Log.w(TAG, "could not start: ${it.javaClass.simpleName}") }
            } else {
                app.stopService(Intent(app, LinkedService::class.java))
            }
        }

        /**
         * Pairs with the computer in [code] (from its QR code): proves the code, saves the computer and turns Linked
         * devices on. Returns the computer's name; throws [atom.linked.LinkException] with a plain reason otherwise.
         */
        suspend fun pair(context: Context, code: PairingCode): String {
            val app = context.applicationContext
            // The code can list several of the computer's addresses; the one that answered is kept for reconnecting.
            val paired = try {
                LinkDialer.pairAt(code, PhoneKey.get(), phoneName(app), { emptyList() })
            } catch (e: atom.linked.LinkException) {
                // No address answered: say why from this phone's own network (a VPN, no Wi-Fi, another network).
                if (e.message?.startsWith(LinkDialer.UNREACHABLE) != true) throw e
                throw atom.linked.LinkException(atom.linked.LinkAdvice.unreachable(PhoneNetwork.read(app), code.hosts))
            }
            val peer = paired.peer
            val name = (peer.peerName ?: code.name).take(PairingCode.MAX_NAME)
            peer.close("paired")
            val now = System.currentTimeMillis()
            LinkedStore.update(app) { it.with(Computer(name, Fingerprints.hex(code.fingerprint), paired.host, code.port, now, now)) }
            sync(app)
            return name
        }

        fun phoneName(context: Context): String =
            runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.take(PairingCode.MAX_NAME) ?: Build.MODEL.take(PairingCode.MAX_NAME)

        private fun channel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.linked_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }
}
