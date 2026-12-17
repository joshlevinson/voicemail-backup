package app.voicemailbackup

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.telecom.TelecomManager

/**
 * Without root, only the default phone app can read and delete voicemails. So this app becomes the
 * phone app for the length of a backup, and then gives the role up.
 *
 * Calls still work meanwhile: see CallService.
 */
class PhoneAppSwitch(private val context: Context) {
    private val roles = context.getSystemService(RoleManager::class.java)
    private val settings = Settings(context)

    private val telecom = context.getSystemService(TelecomManager::class.java)

    val isPhoneApp get() = roles.isRoleHeld(RoleManager.ROLE_DIALER)

    /** The phone app from before the backup, or the built-in one. */
    val previousApp: String? get() = settings.previousPhoneApp ?: telecom.systemDialerPackage

    /** Names of the current and earlier phone apps, if Android switched back to a different one than before. */
    fun changedApps(): Pair<String, String>? {
        val before = settings.previousPhoneApp ?: return null
        val now = telecom.defaultDialerPackage ?: return null
        return if (isPhoneApp || before == now) null else name(now) to name(before)
    }

    fun acceptChange() { settings.previousPhoneApp = null }

    private fun name(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
    }.getOrDefault(pkg)

    /** Android's prompt to make this the phone app. */
    fun switchIntent(): Intent {
        val current = telecom.defaultDialerPackage
        if (current != null && current != context.packageName) settings.previousPhoneApp = current
        setEligible(true)
        return roles.createRequestRoleIntent(RoleManager.ROLE_DIALER)
    }

    /**
     * Gives the role up by no longer qualifying for it. Android then makes the built-in phone app the
     * default, and KILLS THIS APP, because its voicemail permissions are gone. Finish everything first.
     *
     * Android has no way to ask the user to hand the role to another app: it ignores
     * ACTION_CHANGE_DEFAULT_DIALER from apps that target Android 10 or later.
     */
    fun release() = setEligible(false)

    private fun setEligible(on: Boolean) = context.packageManager.setComponentEnabledSetting(
        ComponentName(context, DialActivity::class.java),
        if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        PackageManager.DONT_KILL_APP,
    )
}

/** A phone app must be able to open the dial pad. This passes the request to the previous phone app. */
class DialActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val builtIn = getSystemService(TelecomManager::class.java).systemDialerPackage
        listOfNotNull(PhoneAppSwitch(this).previousApp, builtIn).firstOrNull { app ->
            runCatching { startActivity(Intent(Intent.ACTION_DIAL, intent.data).setPackage(app)) }.isSuccess
        }
        finish()
    }
}
