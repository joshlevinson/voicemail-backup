package app.voicemailbackup

import android.app.Instrumentation
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole backup on a phone without root, with a stand-in for Google Drive. Only runs on an emulator,
 * because it changes the phone app. Switching back makes Android stop the app, and this test with it, so
 * tools/test-no-root.sh checks that part. The script also adds the voicemail this needs.
 */
@RunWith(AndroidJUnit4::class)
class NoRootFlowTest {
    private val i: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(i)
    private val app = i.targetContext

    @Test fun backsUpAsPhoneApp() {
        assumeTrue(android.os.Build.HARDWARE == "ranchu")
        val uploads = mutableListOf<Upload>()
        DriveAuth.tokenForTests = "test"
        BackupWorker.archiveForTests = object : Archive {
            override fun find(key: String) = emptyList<ArchivedFile>()
            override fun upload(upload: Upload): ArchivedFile {
                uploads += upload
                return ArchivedFile(upload.audio.size.toLong(), upload.md5)
            }
        }
        Settings(app).apply { account = "test@example.com"; deleteAfterUpload = true; keepUnplayed = false }
        val phoneApp = PhoneAppSwitch(app)
        assertFalse(phoneApp.isPhoneApp)

        app.startActivity(Intent(app, MainActivity::class.java).putExtra(BackupWorker.EXTRA_START, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val choice = device.wait(Until.findObject(By.text("Voicemail Backup").pkg(PERMISSIONS)), 15_000)
        assertNotNull("Android did not ask to switch the phone app", choice)
        choice.click()
        device.wait(Until.findObject(By.text("Set as default").enabled(true)), 5_000).click()

        val end = System.currentTimeMillis() + 30_000
        while (RunLog.get(app).read().firstOrNull()?.finished != true && System.currentTimeMillis() < end) Thread.sleep(100)
        assertTrue(phoneApp.isPhoneApp)
        val run = RunLog.get(app).read().first()
        assertNull(run.problem)
        assertEquals(listOf(DriveResult.UPLOADED to PhoneResult.DELETED), run.results.map { it.drive to it.phone })
        assertTrue(uploads.single().name.endsWith(" 5550100.mp3"))
        assertTrue(Mp3Encoder.durationMs(uploads.single().audio) >= 12_000)
        assertTrue(ProviderVoicemailStore(app.contentResolver).list().all { it.deleted })
        android.util.Log.i("NoRootFlowTest", "PASSED")
        Thread.sleep(15_000) // Until the app switches back and Android stops it.
        fail("The phone app was not switched back")
    }

    private companion object { const val PERMISSIONS = "com.google.android.permissioncontroller" }
}
