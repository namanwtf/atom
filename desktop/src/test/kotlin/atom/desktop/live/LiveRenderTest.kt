package atom.desktop.live

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atom.desktop.DesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws ATOM Live off-screen over a made-up desktop (a wallpaper and a notes app) in its main states, and guide
 * mode's highlight, and prints each picture (PNG, base64) to the test output as WINDOW_SHOT lines.
 */
class LiveRenderTest {
    private val noop = object : LiveActions {
        override fun send(text: String) = Unit
        override fun stop() = Unit
        override fun mute() = Unit
        override fun end() = Unit
        override fun answer(yes: Boolean) = Unit
        override fun done() = Unit
        override fun mode(mode: LiveMode) = Unit
        override fun settings(pane: SettingsPane) = Unit
    }

    private val base = LiveUi(on = true, voice = VoiceKind.Realtime("openai"), listening = true, shortcut = "⌘⇧Space", endsAt = 1)

    /** The made-up screen under the overlay, so the see-through glass shows something. */
    @Composable
    private fun Desktop() {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF1B3A6B), Color(0xFF6A3D9A), Color(0xFFE07A5F))))) {
            Column(
                Modifier.offset(160.dp, 90.dp).width(760.dp).height(500.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFF7F7F8)),
            ) {
                Row(Modifier.fillMaxWidth().height(44.dp).background(Color(0xFFE9E9EC)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(Color(0xFFFF5F57), Color(0xFFFEBC2E), Color(0xFF28C840)).forEach {
                        Box(Modifier.size(12.dp).clip(RoundedCornerShape(6.dp)).background(it))
                        Spacer(Modifier.width(8.dp))
                    }
                    Spacer(Modifier.width(16.dp))
                    Text("Notes", color = Color(0xFF333333), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(width = 96.dp, height = 28.dp).clip(RoundedCornerShape(7.dp)).background(Color(0xFFFFD60A)), contentAlignment = Alignment.Center) {
                        Text("New Note", color = Color(0xFF3A2E00), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Column(Modifier.padding(24.dp)) {
                    Text("Shopping list", color = Color(0xFF111111), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    listOf("Milk", "Bread", "Tomatoes", "Coffee beans").forEach { Text("•  $it", color = Color(0xFF444444), fontSize = 15.sp) }
                }
            }
        }
    }

    private fun shot(name: String, width: Int = 1280, height: Int = 800, content: @Composable () -> Unit) {
        val scene = ImageComposeScene(width, height) { DesktopTheme { content() } }
        try {
            var t = 0L
            repeat(8) {
                scene.render(t)
                Thread.sleep(30)
                t += 100_000_000L
            }
            val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)?.bytes
            assertTrue(png != null && png.size > 1000, "the $name picture drew nothing")
            println("WINDOW_SHOT $name ${Base64.getEncoder().encodeToString(png)}")
        } finally {
            scene.close()
        }
    }

    @Composable
    private fun PillOnDesktop(ui: LiveUi, typed: String = "") {
        Box(Modifier.fillMaxSize()) {
            Desktop()
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) {
                LivePill(ui, noop, typed, {}, frozenAt = 400f)
            }
        }
    }

    @Test
    fun pillStates() {
        shot("live-listening") { PillOnDesktop(base) }
        shot("live-working") {
            Box(Modifier.fillMaxSize()) {
                PillOnDesktop(base.copy(phase = LivePhase.Acting, doing = "Opening Safari…", heard = "Open apple.com in Safari", controlling = true))
                ControlFrame("⌘⇧Space", pulse = false)
            }
        }
        shot("live-asking") {
            PillOnDesktop(
                base.copy(phase = LivePhase.Asking, question = LiveQuestion("Click “Pay now”", "This would make a payment or purchase."), heard = "Buy the red shoes"),
            )
        }
        shot("live-muted-typing") { PillOnDesktop(base.copy(muted = true, listening = false, said = "Done. Safari is open at apple.com."), typed = "now open the iPhone page") }
        shot("live-needs-permission") {
            PillOnDesktop(LiveUi(on = true, voice = VoiceKind.TypeOnly("x"), shortcut = "⌘⇧Space", problems = listOf(LivePermissions.MAC_SCREEN, LivePermissions.MAC_ACCESS)))
        }
    }

    @Test
    fun guideHighlight() {
        // The New Note button of the made-up Notes window: 160 + 760 - 14 - 96 = 810 from the left, 90 + 8 from the top.
        val mark = GuideMark(810, 98, 96, 28, "Click New Note to start a new list", 1)
        shot("live-guide") {
            Box(Modifier.fillMaxSize()) {
                Desktop()
                GuideLayer(mark, 1280, 800, frozen = true)
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) {
                    LivePill(base.copy(phase = LivePhase.Guiding, mode = LiveMode.Guide, guide = mark, said = mark.caption, heard = "Show me how to make a new note"), noop, "", {}, frozenAt = 400f)
                }
            }
        }
    }
}
