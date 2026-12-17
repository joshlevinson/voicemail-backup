package app.voicemailbackup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val isAutomatic = AUTOMATIC in tags
    private val phoneApp = PhoneAppSwitch(applicationContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (isAutomatic && !phoneApp.isPhoneApp && !RootVoicemailStore.hasRoot()) {
            // Android only lets the user change the phone app, so ask them to start the backup.
            notifyBackupDue()
            return@withContext Result.success()
        }
        // A manual and a scheduled run at the same time could upload the same voicemail twice.
        lock.withLock {
            progress.value = "Backing up…"
            try {
                backUp()
            } finally {
                progress.value = null
                if (phoneApp.isPhoneApp) releaseWhenIdle(applicationContext)
            }
        }
    }

    private suspend fun backUp(): Result {
        val log = RunLog.get(applicationContext)
        val run = log.start(automatic = isAutomatic)
        var problem: String? = null
        return try {
            try {
                attempt(run)
            } catch (e: TokenRejectedException) {
                attempt(run)
            }
            val failed = run.results.values.count { it.error != null }
            if (failed == 0) {
                clearNotification(applicationContext)
                Result.success()
            } else {
                notifyUser(if (failed == 1) "1 voicemail had a problem. Open the app for details."
                    else "$failed voicemails had a problem. Open the app for details.")
                retryOrStop()
            }
        } catch (e: CancellationException) {
            problem = "Android stopped this run early."
            throw e
        } catch (e: NeedsUserException) {
            problem = e.message
            notifyUser(e.message!!)
            Result.failure()
        } catch (e: TokenRejectedException) {
            problem = "Google Drive rejected the sign-in. In Settings, disconnect Google Drive and connect it again."
            notifyUser(problem)
            Result.failure()
        } catch (e: ApiException) {
            problem = "Google sign-in error ${e.statusCode}: ${e.message}"
            notifyUser("Could not sign in to Google Drive. Open the app for details.")
            retryOrStop()
        } catch (e: IOException) {
            problem = "Could not reach Google Drive or read voicemails: ${e.message}"
            retryOrStop()
        } finally {
            run.finish(problem)
        }
    }

    private suspend fun attempt(run: RunLog.Recorder) {
        val settings = Settings(applicationContext)
        val token = DriveAuth.token(applicationContext)
        val job = currentCoroutineContext().job
        val store = if (phoneApp.isPhoneApp) ProviderVoicemailStore(applicationContext.contentResolver)
            else RootVoicemailStore(SuShell(), applicationContext.applicationInfo.sourceDir)
        try {
            BackupEngine(store, archiveForTests ?: DriveArchive(token), Mp3Converter()).run(
                Options(settings.deleteAfterUpload, settings.keepUnplayed),
                onProgress = { current, total ->
                    job.ensureActive()
                    progress.value = "Backing up voicemail $current of $total…"
                },
                onResult = run::add,
            )
        } catch (e: TokenRejectedException) {
            DriveAuth.forget(applicationContext, token)
            throw e
        }
    }

    /** No retries as the phone app: the user should get their own phone app back right away. */
    private fun retryOrStop() = if (runAttemptCount < 3 && !phoneApp.isPhoneApp) Result.retry() else Result.failure()

    private fun notifications() = applicationContext.getSystemService(NotificationManager::class.java)

    private fun notifyUser(text: String) =
        notify(applicationContext, NOTIFICATION, "problems", "Backup problems", "Voicemail backup needs attention", text)

    private fun notifyBackupDue() =
        notify(applicationContext, DUE, "due", "Backup reminders", "Time to back up voicemails",
            "Tap to start. Android will ask you to switch your phone app. It switches back when the backup is done.", startBackup = true)

    companion object {
        private val lock = Mutex()

        /** Text to show during a run, or null when idle. Not saved, so it can't get stuck if Android kills the app. */
        val progress = MutableStateFlow<String?>(null)

        @VisibleForTesting var archiveForTests: Archive? = null

        /** Opens MainActivity and starts a backup. */
        const val EXTRA_START = "start"

        private const val NOTIFICATION = 1
        private const val DUE = 2
        private const val SWITCHED = 3
        private const val AUTOMATIC = "automatic"
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun clearNotification(context: Context) =
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)

        /** Stays during the backup. If something goes wrong, tapping it opens the app, which switches back. */
        fun notifySwitched(context: Context) =
            notify(context, SWITCHED, "switch", "Phone app", "Voicemail Backup is your phone app for now",
                "It switches back when the backup is done. Tap if it doesn't.", ongoing = true)

        private var release: Job? = null

        /** Gives up the phone app role once no backup is running or waiting. Android closes the app when this happens. */
        @Synchronized
        fun releaseWhenIdle(context: Context) {
            val app = context.applicationContext
            if (release?.isActive == true) return
            release = CoroutineScope(Dispatchers.IO).launch {
                val phoneApp = PhoneAppSwitch(app)
                do {
                    // Lets WorkManager save that the run finished, or a run that was just requested start.
                    delay(3000)
                } while (progress.value != null || isQueued(app))
                if (!phoneApp.isPhoneApp) return@launch
                val run = RunLog.get(app).read().firstOrNull()
                notify(app, SWITCHED, "switch", "Phone app", "Voicemail backup finished",
                    listOfNotNull(run?.let { problem(it, false) ?: summary(it, false) }, "Tap for details.").joinToString(". ").replace("..", "."))
                phoneApp.release()
            }
        }

        fun clearDue(context: Context) =
            context.getSystemService(NotificationManager::class.java).cancel(DUE)

        private fun notify(
            context: Context, id: Int, channel: String, channelName: String, title: String, text: String,
            startBackup: Boolean = false, ongoing: Boolean = false,
        ) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(context, MainActivity::class.java).putExtra(EXTRA_START, startBackup)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            manager.notify(id, NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, id, open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(!ongoing)
                .setOngoing(ongoing)
                .build())
        }

        /** [asPhoneApp] skips waiting for a connection, so a backup can't sit unstarted while this is the phone app. */
        fun runNow(context: Context, asPhoneApp: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("now",
                if (asPhoneApp) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<BackupWorker>().apply { if (!asPhoneApp) setConstraints(online) }.build())
        }

        suspend fun isQueued(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("now").first().any { !it.state.isFinished }

        fun setAutomatic(context: Context, on: Boolean, hours: Int) {
            val work = WorkManager.getInstance(context)
            if (on) {
                work.enqueueUniquePeriodicWork(AUTOMATIC, ExistingPeriodicWorkPolicy.UPDATE,
                    PeriodicWorkRequestBuilder<BackupWorker>(hours.toLong(), TimeUnit.HOURS)
                        .setConstraints(online).addTag(AUTOMATIC).build())
            } else {
                work.cancelUniqueWork(AUTOMATIC)
            }
        }
    }
}
