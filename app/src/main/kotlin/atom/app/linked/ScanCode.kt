package atom.app.linked

import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The back camera, reading QR codes until one of them is accepted by [onCode] (it returns true). The camera runs
 * only while this is on screen; no picture is kept.
 */
@Composable
internal fun QrScanner(onCode: (String) -> Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val handle = rememberUpdatedState(onCode)
    // COMPATIBLE draws through a TextureView, which stays inside its box and scrolls with the list. The default
    // SurfaceView is a separate window layer: in a scrolling list it was drawn over the page text and outside the card.
    val preview = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    DisposableEffect(owner) {
        val main = Handler(Looper.getMainLooper())
        val onMain = Executor { main.post(it) }
        val worker = Executors.newSingleThreadExecutor()
        val done = AtomicBoolean(false)
        val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))) }
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            val p = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (disposed) return@addListener
            provider = p
            val shown = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(worker) { image ->
                try {
                    if (!done.get()) {
                        decode(reader, image)?.let { text -> main.post { if (!done.get() && handle.value(text)) done.set(true) } }
                    }
                } finally {
                    image.close()
                }
            }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, shown, analysis)
            }
        }, onMain)
        onDispose {
            disposed = true
            runCatching { provider?.unbindAll() }
            worker.shutdown()
        }
    }
    AndroidView(factory = { preview }, modifier = modifier.clipToBounds())
}

/** The QR code's text in one camera frame (its brightness plane), or null. */
private fun decode(reader: MultiFormatReader, image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer.duplicate()
    val stride = plane.rowStride
    val width = image.width
    val height = image.height
    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val source = runCatching { PlanarYUVLuminanceSource(bytes, stride, height, 0, 0, width, height, false) }.getOrNull() ?: return null
    return try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (e: NotFoundException) {
        null
    } catch (e: Exception) {
        null
    } finally {
        reader.reset()
    }
}
