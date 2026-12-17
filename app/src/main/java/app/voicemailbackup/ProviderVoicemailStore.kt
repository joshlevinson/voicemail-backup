package app.voicemailbackup

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.provider.VoicemailContract.Voicemails
import java.io.IOException

/** Reads voicemails directly. Only works while this is the default phone app. */
class ProviderVoicemailStore(private val resolver: ContentResolver) : VoicemailStore {

    override fun list(): List<Voicemail> = query(null, arrayOf(Voicemails._ID, Voicemails.DATE, Voicemails.DURATION,
        Voicemails.MIME_TYPE, Voicemails.HAS_CONTENT, Voicemails.IS_READ, DELETED)) { c ->
        buildList {
            while (c.moveToNext()) add(Voicemail(
                id = c.getLong(0),
                dateMillis = c.getLong(1),
                durationSeconds = c.getLong(2),
                mimeType = c.getString(3)?.ifBlank { null } ?: "application/octet-stream",
                hasAudio = c.getInt(4) == 1,
                played = c.getInt(5) == 1,
                deleted = c.getInt(6) == 1,
            ))
        }.sortedByDescending { it.dateMillis }
    }

    override fun readAudio(id: Long): ByteArray = guarded {
        resolver.openInputStream(uri(id))?.use { it.readBytes() } ?: throw IOException("the audio could not be opened")
    }

    override fun number(id: Long) = column(id, Voicemails.NUMBER)

    override fun transcript(id: Long) = column(id, Voicemails.TRANSCRIPTION)

    /** Marks the row deleted, like RootVoicemailStore does. */
    override fun delete(id: Long) {
        guarded { resolver.update(uri(id), ContentValues().apply { put(DELETED, 1) }, null, null) }
        val after = column(id, DELETED)
        if (after != null && after != "1") throw IOException("the phone did not delete it")
    }

    private fun column(id: Long, name: String): String? =
        query(id, arrayOf(name)) { if (it.moveToFirst()) it.getString(0) else null }

    private fun <T> query(id: Long?, columns: Array<String>, read: (Cursor) -> T): T = guarded {
        val cursor = resolver.query(if (id == null) Voicemails.CONTENT_URI else uri(id), columns, null, null, null)
            ?: throw IOException("no reply from the voicemail provider")
        cursor.use(read)
    }

    private fun uri(id: Long) = ContentUris.withAppendedId(Voicemails.CONTENT_URI, id)

    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw NotPhoneAppException()
    } catch (e: RuntimeException) {
        throw IOException(e.toString(), e)
    }

    private companion object {
        const val DELETED = "deleted" // Not in the public SDK.
    }
}

class NotPhoneAppException :
    NeedsUserException("This app could not read voicemails, because it was not the phone app. Open it and tap Back up now.")
