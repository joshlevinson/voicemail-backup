package app.voicemailbackup

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import kotlin.system.exitProcess

/**
 * Not used inside the app. RootVoicemailStore starts this with app_process as the system user (1000).
 *
 * The shell user can read voicemails but not change them. The system user can change them, but the
 * "content" command sends no package name for it, which crashes the voicemail provider. This makes
 * the same call with a package name. Hidden APIs are allowed because this is not an app process.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
object VoicemailDeleter {
    private const val AUTHORITY = "com.android.voicemail"

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val id = args.single().toLong()
            val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            val holder = Class.forName("android.app.IActivityManager")
                .getMethod("getContentProviderExternal", String::class.java, Int::class.java, IBinder::class.java, String::class.java)
                .invoke(am, AUTHORITY, 0, Binder(), "voicemail-backup")
                ?: error("voicemail provider not found")
            val provider = holder.javaClass.getField("provider").get(holder)
            val rows = Class.forName("android.content.IContentProvider")
                .getMethod("update", AttributionSource::class.java, Uri::class.java, ContentValues::class.java, Bundle::class.java)
                .invoke(
                    provider,
                    AttributionSource.Builder(1000).setPackageName("android").build(),
                    Uri.parse("content://$AUTHORITY/voicemail/$id"),
                    ContentValues().apply { put("deleted", 1) },
                    null,
                )
            println("updated $rows")
            exitProcess(0)
        } catch (e: Throwable) {
            System.err.println("delete failed: ${e.cause ?: e}")
            exitProcess(1)
        }
    }
}
