package atom.voice.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Matrix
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import atom.voice.live.LiveCamera
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The back camera's picture on the Live screen, and about one frame a second of it to the session ([LiveCamera]).
 * The camera runs only while this view is on screen; leaving the screen closes it (turning the phone does not).
 */
@Composable
internal fun LiveCameraView(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    DisposableEffect(owner) {
        val main = Handler(Looper.getMainLooper())
        val onMain = Executor { main.post(it) }
        val worker = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            val p = runCatching { future.get() }.getOrNull() ?: return@addListener
            if (disposed) return@addListener
            provider = p
            val shown = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            var lastAt = 0L
            analysis.setAnalyzer(worker) { image ->
                try {
                    val now = System.currentTimeMillis()
                    if (now - lastAt >= FRAME_MS) {
                        lastAt = now
                        runCatching { jpeg(image) }.getOrNull()?.let { LiveCamera.offer(it, now) }
                    }
                } finally {
                    image.close()
                }
            }
            runCatching {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, shown, analysis)
            }.onFailure { LiveCamera.show(false) } // no back camera, or it is in use by another app
        }, onMain)
        onDispose {
            disposed = true
            runCatching { provider?.unbindAll() }
            worker.shutdown()
            if (context.findActivity()?.isChangingConfigurations != true) LiveCamera.show(false)
        }
    }
    AndroidView(factory = { preview }, modifier = modifier)
}

private const val FRAME_MS = 900L
private const val MAX_SIDE = 1_024
private const val QUALITY = 70

/** One camera frame as an upright JPEG, at most [MAX_SIDE] pixels on its long side. */
private fun jpeg(image: ImageProxy): ByteArray {
    val raw = image.toBitmap()
    val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(raw.width, raw.height))
    val m = Matrix().apply {
        postScale(scale, scale)
        postRotate(image.imageInfo.rotationDegrees.toFloat())
    }
    val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
    return ByteArrayOutputStream().use { out ->
        upright.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        if (upright !== raw) upright.recycle()
        raw.recycle()
        out.toByteArray()
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
