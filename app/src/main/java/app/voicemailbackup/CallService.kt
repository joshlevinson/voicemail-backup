package app.voicemailbackup

import android.content.Intent
import android.os.IBinder
import android.telecom.InCallService

/**
 * Android requires every phone app to declare a call screen. Returning null says there isn't one, and
 * Android then uses the built-in phone app's call screen instead. Checked on Android 16.
 */
class CallService : InCallService() {
    override fun onBind(intent: Intent?): IBinder? = null
}
