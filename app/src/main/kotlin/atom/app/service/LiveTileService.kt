package atom.app.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import atom.app.ui.MainActivity
import atom.voice.live.Live
import atom.voice.ui.VoiceRoutes

/** The "ATOM Live" Quick Settings tile: starts a Live session (opening ATOM, which Android needs for the microphone) or stops it. */
class LiveTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (Live.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        if (Live.running) {
            Live.stop()
            qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
            return
        }
        if (isLocked) unlockAndRun { open() } else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun open() {
        val intent = MainActivity.routeIntent(this, VoiceRoutes.LIVE_START)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
