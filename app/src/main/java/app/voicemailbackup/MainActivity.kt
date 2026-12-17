package app.voicemailbackup

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Connection { CHECKING, CONNECTED, DISCONNECTED }

data class UiState(
    val connection: Connection = Connection.CHECKING,
    val account: String? = null,
    val driveError: String? = null,
    val deleteAfterUpload: Boolean = true,
    val keepUnplayed: Boolean = true,
    val automatic: Boolean = false,
    val batteryExempt: Boolean = true,
    /** Null until checked. */
    val rooted: Boolean? = null,
    val intervalHours: Int = 6,
    val isPhoneApp: Boolean = false,
    /** Current and earlier phone app names, if they differ after a backup. */
    val phoneAppChanged: Pair<String, String>? = null,
    /** Why the last attempt to start a backup didn't work. */
    val startError: String? = null,
)

class MainActivity : ComponentActivity() {

    private lateinit var settings: Settings
    private var state by mutableStateOf(UiState())

    private lateinit var phoneApp: PhoneAppSwitch
    private var startRequested = false

    private val becomePhoneApp = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (phoneApp.isPhoneApp) {
            BackupWorker.notifySwitched(this)
            BackupWorker.runNow(this, asPhoneApp = true)
        } else {
            phoneApp.release()
            state = state.copy(startError = "The backup did not start, because the phone app was not switched.")
        }
        refresh()
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        try {
            val token = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data).accessToken
            if (token != null) connected(token, newAccount = true) else disconnected()
        } catch (e: ApiException) {
            disconnected(if (e.statusCode == CommonStatusCodes.CANCELED) null else "Google Drive did not connect: ${e.message}")
        } catch (e: Exception) {
            disconnected("Google Drive did not connect: ${e.message}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        phoneApp = PhoneAppSwitch(this)
        if (savedInstanceState == null) startRequested = intent.getBooleanExtra(BackupWorker.EXTRA_START, false)
        refresh()
        setContent {
            AppTheme {
                App(
                    state = state,
                    log = RunLog.get(this),
                    onConnect = ::connect,
                    onDisconnect = ::disconnect,
                    onBackUpNow = ::startBackup,
                    onPhoneAppSettings = ::openPhoneAppSettings,
                    onKeepPhoneApp = { phoneApp.acceptChange(); refresh() },
                    onDeleteAfterUpload = { settings.deleteAfterUpload = it; refresh() },
                    onKeepUnplayed = { settings.keepUnplayed = it; refresh() },
                    onAutomatic = ::setAutomatic,
                    onInterval = ::setInterval,
                    onAllowBackground = ::allowBackground,
                    onOpenFile = { openInDrive(it) },
                )
            }
        }
        work("Google Drive is not available") {
            val token = DriveAuth.tokenOrNull(this)
            if (token != null) connected(token, newAccount = false) else disconnected()
            startIfRequested()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                state = state.copy(rooted = withContext(Dispatchers.IO) { RootVoicemailStore.hasRoot() })
                refresh()
                // The default depends on root, which can change. Save it so the schedule always matches the screen.
                if (settings.automatic && settings.intervalHours == null) setInterval(state.intervalHours)
                startIfRequested()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(BackupWorker.EXTRA_START, false)) startRequested = true
    }

    /** Continues from the reminder notification once root and Google Drive have been checked. */
    private fun startIfRequested() {
        if (!startRequested || state.rooted == null || state.connection == Connection.CHECKING) return
        startRequested = false
        BackupWorker.clearDue(this)
        if (state.connection == Connection.CONNECTED && BackupWorker.progress.value == null) startBackup()
    }

    private fun startBackup() {
        state = state.copy(startError = null)
        when {
            phoneApp.isPhoneApp -> BackupWorker.runNow(this, asPhoneApp = true)
            state.rooted == true -> BackupWorker.runNow(this)
            // Check first, so the phone app isn't switched for a backup that can't work.
            !isOnline() -> state = state.copy(startError = "There is no internet connection. Try again when you're online.")
            else -> launchOrExplain { becomePhoneApp.launch(phoneApp.switchIntent()) }
        }
    }

    private fun isOnline(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun openPhoneAppSettings() =
        launchOrExplain { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }

    private fun launchOrExplain(launch: () -> Unit) {
        try {
            launch()
        } catch (e: RuntimeException) {
            state = state.copy(startError = "Android could not open the phone app setting: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val isPhoneApp = phoneApp.isPhoneApp
        // Also recovers if the app was closed partway through a backup.
        if (isPhoneApp) BackupWorker.releaseWhenIdle(this)
        state = state.copy(
            account = settings.account,
            deleteAfterUpload = settings.deleteAfterUpload,
            keepUnplayed = settings.keepUnplayed,
            automatic = settings.automatic,
            isPhoneApp = isPhoneApp,
            phoneAppChanged = phoneApp.changedApps(),
            intervalHours = settings.intervalHours ?: if (state.rooted == false) 24 else 6,
            batteryExempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
        )
    }

    private fun connect() = work("Google Drive did not connect") {
        val result = DriveAuth.chooseAccount(this)
        val pending = result.pendingIntent
        val token = result.accessToken
        when {
            result.hasResolution() && pending != null ->
                consent.launch(IntentSenderRequest.Builder(pending.intentSender).build())
            token != null -> connected(token, newAccount = true)
            else -> disconnected()
        }
    }

    private fun disconnect() = work("Could not disconnect") {
        DriveAuth.disconnect(this)
        disconnected()
    }

    /** Runs [block] and shows any failure next to the Google Drive setting. */
    private fun work(failure: String, block: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val now = if (state.connection == Connection.CONNECTED) Connection.CONNECTED else Connection.DISCONNECTED
                state = state.copy(connection = now, driveError = "$failure: ${e.message}")
            }
        }
    }

    private fun connected(token: String, newAccount: Boolean) {
        settings.disconnected = false
        if (newAccount) {
            settings.account = null
            BackupWorker.clearNotification(this)
        }
        state = state.copy(connection = Connection.CONNECTED, account = settings.account, driveError = null)
        if (settings.account == null) lifecycleScope.launch {
            // For display and for picking the same account next time, so a failure here is harmless.
            val email = withContext(Dispatchers.IO) { runCatching { DriveArchive(token).accountEmail() }.getOrNull() }
            if (email != null && state.connection == Connection.CONNECTED) {
                settings.account = email
                refresh()
            }
        }
    }

    private fun disconnected(error: String? = null) {
        state = state.copy(connection = Connection.DISCONNECTED, account = null, driveError = error)
    }

    private fun setAutomatic(on: Boolean) {
        settings.automatic = on
        if (on && state.rooted != null) settings.intervalHours = state.intervalHours
        BackupWorker.setAutomatic(this, on, state.intervalHours)
        refresh()
        if (on && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun setInterval(hours: Int) {
        settings.intervalHours = hours
        refresh()
        if (settings.automatic) BackupWorker.setAutomatic(this, true, hours)
    }

    @SuppressLint("BatteryLife")
    private fun allowBackground() = startActivity(
        Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))

    private fun openInDrive(id: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/file/d/$id/view"))) }
    }
}
