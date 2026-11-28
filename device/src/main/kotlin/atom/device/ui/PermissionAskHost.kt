package atom.device.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atom.ui.components.AtomDialogFor
import atom.ui.components.DialogButtons
import atom.ui.permission.PermissionAsk
import atom.ui.permission.PermissionAsks

/**
 * Shows the just-in-time permission requests that tools and features raise through [PermissionAsks]: one at a
 * time, as a small dialog with the one-sentence reason, then the system prompt (or the settings page for special
 * access). Whatever the user answers is remembered, so the same permission is never prompted for again from here.
 * Placed once at the root of the app's UI; it shows nothing until something asks.
 */
@Composable
fun PermissionAskHost() {
    val context = LocalContext.current
    val queue by PermissionAsks.pending.collectAsStateWithLifecycle()
    var requesting by remember { mutableStateOf<PermissionAsk?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        requesting?.let { PermissionAsks.answered(context, it) }
        requesting = null
    }
    val isGranted: (String) -> Boolean = { PermissionAsks.granted(context, it) }
    // An ask the user could no longer connect to what they were doing is dropped, not shown late, and so is one
    // whose permissions were allowed elsewhere meanwhile. Checked again each time the app comes back to the front.
    LifecycleResumeEffect(queue) {
        val now = System.currentTimeMillis()
        queue.filterNot { PermissionAsks.stillWanted(it, now, isGranted) }.forEach(PermissionAsks::drop)
        onPauseOrDispose { }
    }
    val now = System.currentTimeMillis()
    val ask = if (requesting != null) null else queue.firstOrNull { PermissionAsks.stillWanted(it, now, isGranted) }

    AtomDialogFor(
        ask,
        onDismiss = { ask?.let { PermissionAsks.answered(context, it) } },
        title = { "Allow ${it.name}?" },
        summary = { it.reason },
    ) { a ->
        DialogButtons(
            confirmText = if (a.permissions.isEmpty()) "Open settings" else "Continue",
            onConfirm = {
                if (a.permissions.isNotEmpty()) {
                    requesting = a
                    runCatching { launcher.launch(a.permissions.toTypedArray()) }.onFailure {
                        requesting = null
                        PermissionAsks.answered(context, a)
                    }
                } else {
                    PermissionAsks.answered(context, a)
                    a.settings?.let { context.open(it) }
                }
            },
            dismissText = "Not now",
            onDismiss = { PermissionAsks.answered(context, a) },
        )
    }
}
