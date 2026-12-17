package app.voicemailbackup

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RootUnavailableException :
    NeedsUserException("No root access. Allow root for Voicemail Backup in your root manager, such as KernelSU or Magisk.")

class CommandOutput(val exitCode: Int, val stdout: ByteArray, val stderr: String)

fun interface Shell {
    fun run(uid: Int, command: String): CommandOutput
}

/** Runs commands as another user. The voicemail provider crashes when uid 0 calls it, so that is never used. */
class SuShell(private val timeoutSeconds: Long = 60) : Shell {
    override fun run(uid: Int, command: String): CommandOutput {
        val process = try {
            ProcessBuilder("su", uid.toString(), "-c", command).start()
        } catch (e: IOException) {
            throw RootUnavailableException()
        }
        process.outputStream.close()
        val err = ByteArrayOutputStream()
        val errReader = thread { runCatching { process.errorStream.copyTo(err) } }
        val watchdog = thread {
            try {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) process.destroyForcibly()
            } catch (_: InterruptedException) {
            }
        }
        val out = process.inputStream.readBytes()
        val exit = process.waitFor()
        watchdog.interrupt()
        errReader.join(1000)
        return CommandOutput(exit, out, err.toString())
    }
}

class RootVoicemailStore(private val shell: Shell, private val apkPath: String) : VoicemailStore {

    override fun list(): List<Voicemail> {
        if (!hasRoot(shell)) throw RootUnavailableException()
        val out = content("query --uri $URI --projection _id:date:duration:mime_type:has_content:is_read:deleted")
        return out.decodeToString().lines().filter { it.startsWith("Row: ") }.map(::parseRow)
            .sortedByDescending { it.dateMillis }
    }

    override fun readAudio(id: Long) = content("read --uri $URI/$id")

    override fun number(id: Long) = column(id, "number")

    override fun transcript(id: Long) = column(id, "transcription")

    /**
     * Marks the row deleted, as the phone app does. The phone app then removes it from the carrier
     * too. Removing the row outright could let the next sync download the message again.
     */
    override fun delete(id: Long) {
        checked(shell.run(SYSTEM, "CLASSPATH='$apkPath' app_process / ${VoicemailDeleter::class.java.name} $id"))
        val after = column(id, "deleted")
        if (after != null && after != "1") throw IOException("the phone did not delete it")
    }

    /** One column at a time, because text can contain anything, including ", name=" and newlines. */
    private fun column(id: Long, name: String): String? {
        val text = content("query --uri $URI/$id --projection $name").decodeToString()
        val marker = "Row: 0 $name="
        if (!text.startsWith(marker)) {
            if (text.startsWith("No result found")) return null
            throw IOException("unexpected reply from the voicemail provider")
        }
        return text.removePrefix(marker).removeSuffix("\n").takeUnless { it == "NULL" }
    }

    private fun content(args: String) = checked(shell.run(SHELL, "content $args"))

    private fun checked(out: CommandOutput): ByteArray {
        // "content" exits with 0 even when it fails, so error output is the only reliable sign.
        if (out.exitCode != 0 || out.stderr.isNotBlank()) {
            throw IOException(out.stderr.lines().take(2).joinToString(" ").ifBlank { "command failed (${out.exitCode})" })
        }
        return out.stdout
    }

    private fun parseRow(line: String): Voicemail {
        val f = line.substringAfter("Row: ").substringAfter(' ').split(", ")
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        fun num(name: String) = f[name]?.toLongOrNull()
        return Voicemail(
            id = num("_id") ?: throw IOException("could not read the voicemail list"),
            dateMillis = num("date") ?: throw IOException("could not read the voicemail list"),
            durationSeconds = num("duration") ?: 0,
            mimeType = f["mime_type"]?.takeUnless { it == "NULL" || it.isBlank() } ?: "application/octet-stream",
            hasAudio = num("has_content") == 1L,
            played = num("is_read") == 1L,
            deleted = num("deleted") == 1L,
        )
    }

    companion object {
        fun hasRoot(shell: Shell = SuShell()): Boolean = try {
            shell.run(SHELL, "id -u").stdout.decodeToString().trim() == "$SHELL"
        } catch (e: RootUnavailableException) {
            false
        }

        /** Can read voicemails but not change them. */
        private const val SHELL = 2000
        /** Can change voicemails. See VoicemailDeleter. */
        private const val SYSTEM = 1000
        private const val URI = "content://com.android.voicemail/voicemail"
    }
}
