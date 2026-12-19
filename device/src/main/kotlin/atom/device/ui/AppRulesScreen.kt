package atom.device.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import atom.device.apps.AppMatcher
import atom.device.apps.AppRules
import atom.device.apps.Apps
import atom.ui.components.AtomCard
import atom.ui.components.CompactButton
import atom.ui.components.Group
import atom.ui.components.GroupRow
import atom.ui.components.LargeTitleScreen
import atom.ui.components.SectionLabel
import atom.ui.components.SegmentedControl
import atom.ui.feature.FeatureNav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Per-app rules: apps ATOM must never use, and apps where it asks first. */
@Composable
fun AppRulesScreen(nav: FeatureNav) {
    val context = LocalContext.current
    remember { AppRules.init(context) }
    val rules by AppRules.rules.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AppRules.Entry?>(null) }

    if (picking) {
        AppPicker(
            onPick = { pkg, label ->
                picking = false
                editing = AppRules.Entry(pkg, label, AppRules.ruleFor(pkg) ?: AppRules.Rule.Never)
            },
            onDismiss = { picking = false },
        )
    }
    editing?.let { entry ->
        RuleDialog(entry, existing = rules.any { it.packageName == entry.packageName }) { rule, remove ->
            editing = null
            when {
                remove -> AppRules.set(entry.packageName, entry.label, null)
                rule != null -> AppRules.set(entry.packageName, entry.label, rule)
            }
        }
    }

    LargeTitleScreen(title = "App rules", onBack = nav::back) {
        item {
            AtomCard {
                Text(
                    "Keep ATOM out of an app, or make it check with you first. These rules are checked in code before " +
                        "every step, whatever the model decides.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CompactButton("Add an app", { picking = true })
            }
        }
        val never = rules.filter { it.rule == AppRules.Rule.Never }
        val ask = rules.filter { it.rule == AppRules.Rule.Ask }
        if (never.isNotEmpty()) item(key = "never") { RuleGroup("Never use", never) { editing = it } }
        if (ask.isNotEmpty()) item(key = "ask") { RuleGroup("Ask me first", ask) { editing = it } }
        if (rules.isEmpty()) {
            item {
                Text(
                    "No rules yet. ATOM may use any app you ask it to.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun RuleGroup(title: String, entries: List<AppRules.Entry>, onEdit: (AppRules.Entry) -> Unit) {
    Column {
        SectionLabel(title)
        Group {
            entries.forEach { e ->
                GroupRow(
                    title = e.label,
                    subtitle = if (e.rule == AppRules.Rule.Never) "ATOM won't open, read or act in it" else "ATOM asks once per task",
                    onClick = { onEdit(e) },
                )
            }
        }
    }
}

@Composable
private fun RuleDialog(entry: AppRules.Entry, existing: Boolean, onDone: (AppRules.Rule?, Boolean) -> Unit) {
    var rule by remember(entry) { mutableStateOf(entry.rule) }
    val options = listOf(AppRules.Rule.Never, AppRules.Rule.Ask)
    AlertDialog(
        onDismissRequest = { onDone(null, false) },
        title = { Text(entry.label) },
        text = {
            Column {
                SegmentedControl(
                    options = listOf("Never use" to null, "Ask me first" to null),
                    selected = options.indexOf(rule),
                    onSelect = { rule = options[it] },
                )
                Text(
                    if (rule == AppRules.Rule.Never) "ATOM won't open this app, read its screen, act in it or send through it."
                    else "ATOM asks you once per task before it uses this app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onDone(rule, false) }) { Text("Save") } },
        dismissButton = {
            if (existing) TextButton(onClick = { onDone(null, true) }) { Text("Remove rule") }
            else TextButton(onClick = { onDone(null, false) }) { Text("Cancel") }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun AppPicker(onPick: (String, String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            Apps.launchable(context)
                .map { it.entry }
                .filter { it.packageName != context.packageName }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
                .map { it.packageName to it.label }
        }
    }
    val shown = remember(query, apps) {
        if (query.isBlank()) apps
        else {
            val q = AppMatcher.normalize(query)
            apps.filter { (pkg, label) -> AppMatcher.normalize(label).contains(q) || pkg.contains(query.trim(), ignoreCase = true) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose an app") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(shown, key = { it.first }) { (pkg, label) ->
                        GroupRow(title = label, subtitle = pkg, onClick = { onPick(pkg, label) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}
