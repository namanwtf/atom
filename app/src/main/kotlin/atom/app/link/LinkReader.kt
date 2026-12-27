package atom.app.link

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import atom.app.ondevice.TextReading
import io.github.namanwtf.cosmos.ICosmosProvider
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * `ai.read_text` for one app of the suite ([CosmosAi.Reader]). The picture is fetched once, with the one-time URI the
 * caller sent, from the caller's own Cosmos Link service, found in its package and checked against its pinned key.
 * It is read in memory with ATOM's on-device text reading ([TextReading]) and nothing of it is kept: the bytes are
 * wiped and the picture freed before the answer goes back, also when reading fails. Nothing is written to disk.
 */
internal class LinkReader(private val app: Context, private val caller: LinkCallers.Caller) : CosmosAi.Reader {
    override fun ready(): String? = if (TextReading.state.value == TextReading.State.Ready) MODEL_NAME else null

    override suspend fun readText(r: CosmosAi.Read): CosmosAi.ReadResult {
        val started = SystemClock.elapsedRealtime()
        return withTimeoutOrNull(r.deadlineMs) {
            val bytes = fetch(r.input)
            try {
                if (!CosmosAi.sniff(bytes, r.mime)) throw CosmosAi.unsupportedMedia()
                val (bitmap, sample) = decode(bytes)
                try {
                    // Leave a moment to answer before the caller's deadline.
                    val budget = (r.deadlineMs - (SystemClock.elapsedRealtime() - started) - 1_000L).coerceAtLeast(1_000L)
                    val lines = TextReading.readNow(bitmap, budget) ?: throw CosmosAi.readingOff()
                    CosmosAi.ReadResult(
                        lines.map {
                            CosmosAi.Line(
                                it.text, it.confidence,
                                it.left * sample, it.top * sample, (it.right - it.left) * sample, (it.bottom - it.top) * sample,
                            )
                        },
                        MODEL_NAME,
                        bytes.size.toLong(),
                    )
                } finally {
                    bitmap.recycle()
                }
            } finally {
                bytes.fill(0)
            }
        } ?: throw CosmosAi.timeout()
    }

    /** The file, read to its end from the caller's `open(uri)`; [CosmosAi.Refused] when it cannot be had. */
    private suspend fun fetch(uri: String): ByteArray {
        val component = component() ?: throw CosmosAi.notFound()
        var conn: ServiceConnection? = null
        try {
            val provider = withTimeoutOrNull(BIND_MS) {
                suspendCancellableCoroutine<ICosmosProvider?> { cont ->
                    val c = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            if (cont.isActive) cont.resume(ICosmosProvider.Stub.asInterface(binder))
                        }

                        override fun onServiceDisconnected(name: ComponentName) {}

                        override fun onNullBinding(name: ComponentName) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    conn = c
                    val bound = runCatching { app.bindService(Intent().setComponent(component), c, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
                    if (!bound && cont.isActive) cont.resume(null)
                }
            } ?: throw CosmosAi.notFound()
            return withContext(Dispatchers.IO) {
                val opened: ParcelFileDescriptor? = try {
                    provider.open(uri)
                } catch (e: IllegalStateException) {
                    throw if (e.message == "busy") CosmosAi.busy() else CosmosAi.notFound()
                } catch (e: IllegalArgumentException) {
                    throw if (e.message == "too_large") CosmosAi.tooLarge() else CosmosAi.notFound()
                } catch (e: Exception) {
                    throw CosmosAi.notFound()
                }
                readAll(opened ?: throw CosmosAi.notFound())
            }
        } finally {
            conn?.let { runCatching { app.unbindService(it) } }
        }
    }

    /** The caller's Link service, only in the caller's own package and only while it carries the caller's pinned key. */
    private fun component(): ComponentName? {
        if (!LinkCallers.pinned(app, caller)) return null
        val pm = app.packageManager
        val intent = Intent(EngramMemory.ACTION_LINK).setPackage(caller.pkg)
        val service = runCatching { pm.queryIntentServices(intent, 0) }.getOrNull()?.firstOrNull()?.serviceInfo ?: return null
        if (service.packageName != caller.pkg || LinkCallers.certificate(pm, service.packageName) != caller.cert) return null
        return ComponentName(service.packageName, service.name)
    }

    private fun readAll(pfd: ParcelFileDescriptor): ByteArray {
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > MAX_FILE_BYTES) throw CosmosAi.tooLarge()
                    out.write(buf, 0, n)
                }
                return out.toByteArray()
            } finally {
                buf.fill(0)
            }
        }
    }

    /** Decodes within limits; the second value is how much the picture was shrunk to fit them. */
    private fun decode(bytes: ByteArray): Pair<Bitmap, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) throw CosmosAi.unsupportedMedia()
        if (w.toLong() * h > MAX_SOURCE_PIXELS) throw CosmosAi.tooLarge()
        var sample = 1
        while (maxOf(w, h) / sample > MAX_SIDE || (w.toLong() / sample) * (h.toLong() / sample) > MAX_PIXELS) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw CosmosAi.unsupportedMedia()
        return bitmap to sample
    }

    companion object {
        const val MODEL_NAME = "PP-OCRv6 small (on this phone)"
        private const val BIND_MS = 5_000L
        /** The largest file ATOM takes; a larger one is `too_large`. */
        private const val MAX_FILE_BYTES = 25 * 1024 * 1024
        /** A picture larger than this is refused before it is decoded. */
        private const val MAX_SOURCE_PIXELS = 100_000_000L
        /** What is read at most: a larger picture is shrunk by halves until it fits. */
        private const val MAX_SIDE = 4_096
        private const val MAX_PIXELS = 16_000_000L
    }
}
