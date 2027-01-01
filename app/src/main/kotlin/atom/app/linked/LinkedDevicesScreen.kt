package atom.app.linked

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atom.app.R
import atom.linked.Fingerprints
import atom.linked.LinkException
import atom.linked.PairingCode
import atom.ui.components.ArrowRow
import atom.ui.components.AtomRow
import atom.ui.components.CheckboxRow
import atom.ui.components.CompactButton
import atom.ui.components.Group
import atom.ui.components.LargeTitleScreen
import atom.ui.components.SectionLabel
import atom.ui.components.SwitchRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

const val LINKED_ROUTE = "settings-linked-devices"

/**
 * Settings > Linked devices (docs/V5.md): one switch, Pair a computer (scan its QR code), the linked computers and
 * what they may use. Ports, addresses and keys stay out of sight except the phone's key in one line at the end.
 */
@Composable
fun LinkedDevicesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val state by LinkedStore.state(app).collectAsStateWithLifecycle()
    val states by LinkedService.states.collectAsStateWithLifecycle()
    val s = state ?: LinkedState()
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // The computer just paired, offered "Copy my AI setup" first; otherwise the first connected one.
    var justPaired by remember { mutableStateOf<String?>(null) }
    var copying by remember { mutableStateOf(false) }
    val notCode = stringResource(R.string.linked_not_code)
    val pairing = stringResource(R.string.linked_pairing)
    val pairingBack = stringResource(R.string.linked_pairing_back)
    val cameraNeeded = stringResource(R.string.linked_camera_needed)
    val cameraAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else message = cameraNeeded
    }
    val key by produceState<String?>(null) { value = withContext(Dispatchers.IO) { runCatching { Fingerprints.short(PhoneKey.get().fingerprint) }.getOrNull() } }

    fun onScanned(text: String): Boolean {
        val code = PairingCode.parse(text)
        if (code == null) {
            message = notCode
            return false
        }
        scanning = false
        message = pairing
        scope.launch {
            message = try {
                // No error yet while the computer may still dial this phone: only what is happening now.
                val name = withContext(Dispatchers.IO) {
                    LinkedService.pair(app, code, onWaiting = { scope.launch { if (message == pairing) message = pairingBack } })
                }
                justPaired = Fingerprints.hex(code.fingerprint)
                app.getString(R.string.linked_paired, name)
            } catch (e: LinkException) {
                app.getString(R.string.linked_pair_failed, e.message ?: "")
            } catch (e: Exception) {
                app.getString(R.string.linked_pair_failed, e.javaClass.simpleName)
            }
        }
        return true
    }

    fun change(f: (LinkedState) -> LinkedState) {
        LinkedStore.update(app, f)
        LinkedService.sync(app)
    }

    LargeTitleScreen(title = stringResource(R.string.linked_title), onBack = { if (scanning) scanning = false else onBack() }) {
        item(key = "intro") {
            Text(
                stringResource(R.string.linked_intro),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (scanning) {
            item(key = "scan") {
                Group {
                    Text(
                        stringResource(R.string.linked_scan_title),
                        style = MiuixTheme.textStyles.body1,
                        modifier = Modifier.padding(16.dp),
                    )
                    Box(
                        Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        QrScanner(onCode = ::onScanned, modifier = Modifier.fillMaxSize())
                        // Where to hold the code.
                        Box(Modifier.fillMaxSize(0.7f).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(20.dp)))
                    }
                    Box(Modifier.padding(16.dp)) {
                        CompactButton(text = stringResource(R.string.linked_cancel), onClick = { scanning = false }, primary = false)
                    }
                }
            }
        }
        message?.let { m ->
            item(key = "message") {
                Text(m, style = MiuixTheme.textStyles.body1, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        val offer = s.computers.firstOrNull { it.fingerprint == justPaired }
            ?: s.computers.firstOrNull { s.on && states[it.fingerprint] == LinkedService.Status.Connected }
        offer?.let { c ->
            item(key = "setup") {
                Group {
                    AtomRow(
                        title = stringResource(R.string.linked_setup, c.name),
                        summary = stringResource(R.string.linked_setup_sub, c.name),
                        icon = Icons.Rounded.Computer,
                        end = {
                            CompactButton(
                                text = stringResource(R.string.linked_setup_button),
                                enabled = !copying,
                                onClick = {
                                    copying = true
                                    message = app.getString(R.string.linked_setup_sending)
                                    scope.launch {
                                        message = try {
                                            withContext(Dispatchers.IO) { LinkedService.sendSetup(app, c.fingerprint) }
                                        } catch (e: LinkException) {
                                            app.getString(R.string.linked_setup_failed, e.message ?: "")
                                        } catch (e: Exception) {
                                            app.getString(R.string.linked_setup_failed, e.javaClass.simpleName)
                                        }
                                        copying = false
                                    }
                                },
                            )
                        },
                    )
                }
            }
        }
        item(key = "g-main") {
            Group {
                SwitchRow(
                    title = stringResource(R.string.linked_switch),
                    summary = stringResource(R.string.linked_switch_sub),
                    checked = s.on && s.computers.isNotEmpty(),
                    enabled = s.computers.isNotEmpty(),
                    onCheckedChange = { on -> change { it.copy(on = on) } },
                    icon = Icons.Rounded.Devices,
                )
                ArrowRow(
                    title = stringResource(R.string.linked_pair),
                    summary = stringResource(R.string.linked_pair_sub),
                    icon = Icons.Rounded.QrCodeScanner,
                    onClick = {
                        message = null
                        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                        else cameraAsk.launch(Manifest.permission.CAMERA)
                    },
                )
            }
        }
        item(key = "h-devices") { SectionLabel(stringResource(R.string.linked_section_devices)) }
        item(key = "g-devices") {
            Group {
                if (s.computers.isEmpty()) {
                    AtomRow(title = stringResource(R.string.linked_none), icon = Icons.Rounded.Computer)
                }
                s.computers.forEach { c ->
                    val st = when {
                        !s.on -> stringResource(R.string.linked_state_off)
                        states[c.fingerprint] == LinkedService.Status.Connected -> stringResource(R.string.linked_state_connected)
                        states[c.fingerprint] == LinkedService.Status.Connecting -> stringResource(R.string.linked_state_connecting)
                        else -> stringResource(R.string.linked_state_offline)
                    }
                    AtomRow(
                        title = c.name,
                        summary = st,
                        icon = Icons.Rounded.Computer,
                        end = {
                            CompactButton(
                                text = stringResource(R.string.linked_remove),
                                onClick = { change { it.without(c.fingerprint) } },
                                primary = false,
                            )
                        },
                    )
                }
            }
        }
        item(key = "h-allow") { SectionLabel(stringResource(R.string.linked_section_allow)) }
        item(key = "g-allow") {
            Group {
                PhoneOffer.Group.entries.forEach { g ->
                    val (title, summary, icon) = when (g) {
                        PhoneOffer.Group.NOTIFICATIONS -> Triple(R.string.linked_allow_notifications, R.string.linked_allow_notifications_sub, Icons.Rounded.Notifications)
                        PhoneOffer.Group.SETTINGS -> Triple(R.string.linked_allow_settings, R.string.linked_allow_settings_sub, Icons.Rounded.Tune)
                        PhoneOffer.Group.PERSONAL -> Triple(R.string.linked_allow_personal, R.string.linked_allow_personal_sub, Icons.Rounded.Contacts)
                        PhoneOffer.Group.TASKS -> Triple(R.string.linked_allow_tasks, R.string.linked_allow_tasks_sub, Icons.Rounded.PhoneAndroid)
                        PhoneOffer.Group.MEMORY -> Triple(R.string.linked_allow_memory, R.string.linked_allow_memory_sub, Icons.Rounded.Psychology)
                    }
                    CheckboxRow(
                        title = stringResource(title),
                        summary = stringResource(summary),
                        checked = g.id in s.allowed,
                        onCheckedChange = { on -> change { it.allowing(g.id, on) } },
                        icon = icon,
                    )
                }
            }
        }
        key?.let { k ->
            item(key = "key") {
                Text(
                    stringResource(R.string.linked_key, k),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}
