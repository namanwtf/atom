package atom.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import atom.core.io.deleteTreeNoFollow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws the window off-screen, as it looks with no phone yet and while a pairing code shows, and prints each picture
 * (PNG, base64) to the test output, so a build log shows what the window looks like without a screen.
 */
class WindowRenderTest {
    private val dir: File = Files.createTempDirectory("atom-render-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        dir.deleteTreeNoFollow()
    }

    @Test
    fun theWindowDraws() {
        val book = PhoneBook(File(dir, "phones.json"))
        val hub = Hub(DesktopKey.load(dir), book, "Desk", 0)
        try {
            val model = WindowModel(dir, book, hub, scope, SharingStore(File(dir, "sharing.json")))
            shot("empty", model)
            model.startPairing("192.168.1.20")
            shot("pairing", model)
        } finally {
            hub.stop()
        }
    }

    private fun shot(name: String, model: WindowModel) {
        val scene = ImageComposeScene(980, 680) {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface(Modifier.fillMaxSize()) { AtomWindow(model) } }
        }
        try {
            scene.render()
            val png = scene.render(100_000_000L).encodeToData(EncodedImageFormat.PNG)?.bytes
            assertTrue(png != null && png.size > 1000, "the $name window drew nothing")
            println("WINDOW_SHOT $name ${Base64.getEncoder().encodeToString(png)}")
        } finally {
            scene.close()
        }
    }
}
