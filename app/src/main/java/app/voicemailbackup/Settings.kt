package app.voicemailbackup

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class Settings(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var automatic by flag("automatic", false)
    var deleteAfterUpload by flag("deleteAfterUpload", true)
    var keepUnplayed by flag("keepUnplayed", true)

    /** Set by the Disconnect button, so nothing uploads even if Google still has a working token. */
    var disconnected by flag("disconnected", false)

    /** Hours between automatic backups, or null if the user hasn't chosen. */
    var intervalHours: Int?
        get() = prefs.getInt("intervalHours", 0).takeIf { it > 0 }
        set(v) = prefs.edit { putInt("intervalHours", v ?: 0) }

    /** The phone app to switch back to. See PhoneAppSwitch. */
    var previousPhoneApp: String?
        get() = prefs.getString("previousPhoneApp", null)
        set(v) = prefs.edit { putString("previousPhoneApp", v) }

    /** Email address of the connected Google account, if known. */
    var account: String?
        get() = prefs.getString("account", null)
        set(v) = prefs.edit { putString("account", v) }

    private fun flag(key: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            prefs.edit { putBoolean(key, value) }
    }
}
