package app.voicemailbackup

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun App(
    state: UiState,
    log: RunLog,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onBackUpNow: () -> Unit,
    onPhoneAppSettings: () -> Unit,
    onKeepPhoneApp: () -> Unit,
    onDeleteAfterUpload: (Boolean) -> Unit,
    onKeepUnplayed: (Boolean) -> Unit,
    onAutomatic: (Boolean) -> Unit,
    onInterval: (Int) -> Unit,
    onAllowBackground: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    var inSettings by rememberSaveable { mutableStateOf(false) }
    val progress by BackupWorker.progress.collectAsState()
    val version by log.version.collectAsState()
    val runs by produceState<List<Run>?>(null, version) { value = withContext(Dispatchers.IO) { log.read() } }

    if (inSettings) {
        BackHandler { inSettings = false }
        SettingsScreen(state, progress != null, { inSettings = false }, onConnect, onDisconnect,
            onDeleteAfterUpload, onKeepUnplayed, onAutomatic, onInterval, onAllowBackground)
    } else {
        HistoryScreen(state, runs, progress, { inSettings = true }, onConnect, onBackUpNow, onPhoneAppSettings, onKeepPhoneApp, onOpenFile)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryScreen(
    state: UiState,
    runs: List<Run>?,
    progress: String?,
    onSettings: () -> Unit,
    onConnect: () -> Unit,
    onBackUpNow: () -> Unit,
    onPhoneAppSettings: () -> Unit,
    onKeepPhoneApp: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    // Only runs the user has tapped are stored here. Otherwise the newest run is open and the rest are closed.
    val toggled = rememberSaveable(saver = toggleSaver) { mutableStateMapOf<String, Boolean>() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Voicemail Backup") }, actions = {
            IconButton(onClick = onSettings) { Icon(painterResource(R.drawable.ic_settings), "Settings") }
        })
    }) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp,
                top = inner.calculateTopPadding() + 8.dp, bottom = inner.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "now") { NowCard(state, progress, onConnect, onBackUpNow, onPhoneAppSettings, onKeepPhoneApp) }
            item(key = "title") { SectionTitle("Past runs") }
            if (runs != null && runs.isEmpty()) item(key = "empty") {
                Text("No runs yet. Each backup will be listed here with its files.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(runs.orEmpty(), key = { it.id }) { run ->
                val newest = run.id == runs?.firstOrNull()?.id
                val open = toggled[run.id] ?: newest
                RunCard(run, active = newest && progress != null && !run.finished, open, { toggled[run.id] = !open }, onOpenFile)
            }
        }
    }
}

private val toggleSaver = androidx.compose.runtime.saveable.listSaver<androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>, String>(
    save = { map -> map.flatMap { listOf(it.key, it.value.toString()) } },
    restore = { saved -> mutableStateMapOf<String, Boolean>().apply { saved.chunked(2).forEach { put(it[0], it[1].toBoolean()) } } },
)

@Composable
private fun NowCard(
    state: UiState, progress: String?, onConnect: () -> Unit, onBackUpNow: () -> Unit,
    onPhoneAppSettings: () -> Unit, onKeepPhoneApp: () -> Unit,
) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                progress != null -> {
                    Text(progress, style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                state.isPhoneApp -> {
                    Text("Switching your phone app back…", style = MaterialTheme.typography.titleMedium)
                    Text("Android will close this app when that's done. The results stay in the list below.")
                    TextButton(onPhoneAppSettings) { Text("Switch back in Android settings instead") }
                }
                state.phoneAppChanged != null -> {
                    val (now, before) = state.phoneAppChanged
                    Text("Your phone app is now $now", style = MaterialTheme.typography.titleMedium)
                    Text("You used $before before the backup. Android only lets you change it back in its settings.")
                    Button(onPhoneAppSettings) { Text("Open Android settings") }
                    TextButton(onKeepPhoneApp) { Text("Keep $now") }
                }
                state.connection == Connection.CHECKING -> Text("Checking Google Drive…", style = MaterialTheme.typography.titleMedium)
                state.connection == Connection.DISCONNECTED -> {
                    Text("Google Drive is not connected", style = MaterialTheme.typography.titleMedium)
                    Text(state.driveError ?: "Connect it to start backing up voicemails.")
                    Button(onConnect) { Text("Connect Google Drive") }
                }
                else -> {
                    Text(when {
                        !state.automatic && state.rooted == false -> "Reminders are off"
                        !state.automatic -> "Automatic backup is off"
                        state.rooted == false -> "Reminding you ${intervalText(state.intervalHours)}"
                        else -> "Backing up ${intervalText(state.intervalHours)}"
                    }, style = MaterialTheme.typography.titleMedium)
                    Text(if (state.deleteAfterUpload) "Voicemails are deleted from this phone after upload."
                        else "Voicemails stay on this phone after upload.")
                    if (state.rooted == false) Text("Android will ask you to make this your phone app. It switches back when the backup is done.")
                    if (state.startError != null) Text(state.startError, color = MaterialTheme.colorScheme.error)
                    Button(onBackUpNow, enabled = state.rooted != null) { Text("Back up now") }
                }
            }
        }
    }
}

@Composable
private fun RunCard(run: Run, active: Boolean, open: Boolean, onToggle: () -> Unit, onOpenFile: (String) -> Unit) {
    val context = LocalContext.current
    val problem = problem(run, active)
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    DateUtils.formatDateTime(context, run.startedMillis, DateUtils.FORMAT_SHOW_DATE or
                        DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(summary(run, active), style = MaterialTheme.typography.bodyMedium)
            }
            Icon(painterResource(R.drawable.ic_expand), null, Modifier.rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(bottom = 8.dp)) {
                Text(if (run.automatic) "Started automatically" else "Started by you",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (problem != null) Text(problem, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                run.results.forEach { FileRow(it, onOpenFile) }
            }
        }
    }
}

@Composable
private fun FileRow(r: FileResult, onOpenFile: (String) -> Unit) {
    val id = r.driveId?.takeIf { it.isNotEmpty() }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
    Column(
        Modifier.fillMaxWidth()
            .then(if (id != null) Modifier.clickable(onClickLabel = "Open in Google Drive") { onOpenFile(id) } else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(r.name, style = MaterialTheme.typography.bodyLarge)
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text("${driveText(r)} · ${lengthText(r.durationSeconds)} long", style = MaterialTheme.typography.bodyMedium, color = muted)
        Text(phoneText(r), style = MaterialTheme.typography.bodyMedium, color = muted)
        if (r.note != null) Text(r.note, style = MaterialTheme.typography.bodyMedium, color = muted)
        if (r.error != null) Text("Problem: ${r.error}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(
    state: UiState,
    running: Boolean,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onDeleteAfterUpload: (Boolean) -> Unit,
    onKeepUnplayed: (Boolean) -> Unit,
    onAutomatic: (Boolean) -> Unit,
    onInterval: (Int) -> Unit,
    onAllowBackground: () -> Unit,
) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "Back") }
        })
    }) { inner ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(inner).padding(bottom = 16.dp)) {
            val side = Modifier.padding(horizontal = 16.dp)

            SectionTitle("Google Drive", side)
            Column(side.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when (state.connection) {
                    Connection.CHECKING -> "Checking Google Drive…"
                    Connection.DISCONNECTED -> "Not connected"
                    Connection.CONNECTED -> state.account?.let { "Connected as $it" } ?: "Connected"
                }, style = MaterialTheme.typography.bodyLarge)
                if (state.driveError != null) Text(state.driveError, color = MaterialTheme.colorScheme.error)
                Text("Voicemails are saved in the Voicemail Backup folder. Disconnecting does not delete them from Drive.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (state.connection) {
                    Connection.CHECKING -> {}
                    Connection.DISCONNECTED -> Button(onConnect) { Text("Connect Google Drive") }
                    Connection.CONNECTED -> OutlinedButton(onDisconnect, enabled = !running) { Text("Disconnect") }
                }
            }

            SectionTitle("Schedule", side)
            if (state.rooted == false) {
                SwitchRow("Remind me to back up", "This phone isn't rooted, so each backup needs you to approve switching the phone app for a moment. " +
                    "You'll get a notification when it's time.", state.automatic, true, onAutomatic)
            } else {
                SwitchRow("Back up automatically", "Android may delay a backup to save battery.", state.automatic, true, onAutomatic)
            }
            Row(side.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(6, 24, 168).forEach { hours ->
                    FilterChip(state.intervalHours == hours, { onInterval(hours) },
                        { Text(intervalText(hours).replaceFirstChar(Char::uppercase)) }, enabled = state.automatic)
                }
            }
            if (state.automatic && !state.batteryExempt) Column(side.padding(bottom = 8.dp)) {
                Text("Android may stop backups to save battery.", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onAllowBackground) { Text("Allow running in the background") }
            }

            SectionTitle("After upload", side)
            SwitchRow("Delete from phone",
                "This may also delete the voicemail from your carrier. A voicemail is only deleted after Drive confirms the upload arrived intact.",
                state.deleteAfterUpload, true, onDeleteAfterUpload)
            SwitchRow("Keep voicemails I haven't played", "They are uploaded now and deleted after you play them.",
                state.keepUnplayed, state.deleteAfterUpload, onKeepUnplayed)

            SectionTitle("About", side)
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            Column(side.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Voicemail Backup ${BuildConfig.VERSION_NAME}. Open source under the MIT license.",
                    style = MaterialTheme.typography.bodyMedium)
                Text("MP3 encoding uses jump3r, a Java version of LAME, under the LGPL 2.1.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ uri.openUri("https://github.com/joshlevinson/voicemail-backup") }) { Text("Source code") }
                TextButton({ uri.openUri("https://joshlevinson.github.io/voicemail-backup-site/privacy.html") }) { Text("Privacy policy") }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun SwitchRow(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        }
        Switch(on, null, enabled = enabled)
    }
}
