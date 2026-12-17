package app.voicemailbackup

import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class Voicemail(
    val id: Long,
    val dateMillis: Long,
    val durationSeconds: Long,
    val mimeType: String,
    val hasAudio: Boolean,
    val played: Boolean,
    val deleted: Boolean,
)

data class ArchivedFile(
    val size: Long,
    /** Checksum of what Drive holds now. */
    val md5: String,
    val id: String = "",
    val name: String = "",
    /** Checksum this app recorded when it made the file, or empty if it didn't. */
    val originalMd5: String = "",
)

class Upload(
    val key: String,
    val name: String,
    val mimeType: String,
    val description: String,
    val createdMillis: Long,
    val audio: ByteArray,
) {
    val md5 = md5(audio)
}

interface VoicemailStore {
    fun list(): List<Voicemail>
    fun readAudio(id: Long): ByteArray
    fun number(id: Long): String?
    fun transcript(id: Long): String?
    /** Must throw unless the voicemail is confirmed deleted. */
    fun delete(id: Long)
}

interface Archive {
    /** Files already stored under this key, not counting trashed ones. */
    fun find(key: String): List<ArchivedFile>
    /** Returns what the server says it stored. */
    fun upload(upload: Upload): ArchivedFile
}

data class Options(val deleteAfterUpload: Boolean, val keepUnplayed: Boolean)

enum class DriveResult { UPLOADED, ALREADY_THERE, NO_AUDIO_YET, FAILED }
enum class PhoneResult { DELETED, KEPT, KEPT_UNPLAYED, DELETE_FAILED }

/** What happened to one voicemail in one run. */
data class FileResult(
    /** Stays the same for the same voicemail, so a repeated attempt can replace the earlier one. */
    val key: String,
    val name: String,
    val durationSeconds: Long,
    val drive: DriveResult,
    val phone: PhoneResult,
    val driveId: String? = null,
    val error: String? = null,
    /** Worth telling the user, but not a problem. */
    val note: String? = null,
)

/** Something the user has to fix. Stops the whole run. */
open class NeedsUserException(message: String) : Exception(message)

/** Drive rejected the access token. Stops the run so it can restart with a new one. */
class TokenRejectedException : Exception("Google Drive rejected the sign-in")

class BackupEngine(
    private val store: VoicemailStore,
    private val archive: Archive,
    private val converter: AudioConverter,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    /** Calls [onResult] as each voicemail finishes, so results are kept even if the run is cut short. */
    fun run(
        options: Options,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> },
        onResult: (FileResult) -> Unit,
    ) {
        val voicemails = store.list().filterNot { it.deleted }
        voicemails.forEachIndexed { i, vm ->
            onProgress(i + 1, voicemails.size)
            onResult(backUp(vm, options))
        }
    }

    private fun backUp(vm: Voicemail, options: Options): FileResult {
        val unfinished = FileResult("${vm.dateMillis}", "Voicemail from ${stamp(vm)}", vm.durationSeconds,
            DriveResult.FAILED, PhoneResult.KEPT)
        if (!vm.hasAudio) return unfinished.copy(drive = DriveResult.NO_AUDIO_YET)

        val inDrive = try {
            store(vm, unfinished)
        } catch (e: IOException) {
            return unfinished.copy(error = e.message)
        }

        // Nothing reaches this point unless Drive reported a matching size and checksum.
        if (!options.deleteAfterUpload) return inDrive
        if (options.keepUnplayed && !vm.played) return inDrive.copy(phone = PhoneResult.KEPT_UNPLAYED)
        return try {
            store.delete(vm.id)
            inDrive.copy(phone = PhoneResult.DELETED)
        } catch (e: IOException) {
            inDrive.copy(phone = PhoneResult.DELETE_FAILED, error = e.message)
        }
    }

    private fun store(vm: Voicemail, base: FileResult): FileResult {
        val audio = store.readAudio(vm.id)
        if (audio.isEmpty()) throw IOException("the audio was empty")
        // Not the row id: that changes if the phone app downloads the message again.
        val key = "${vm.dateMillis}-${md5(audio)}"
        if (vm.mimeType.lowercase() in MP3_TYPES) return put(vm, base, key, audio, vm.mimeType)

        val mp3Key = "$key-mp3"
        findIntact(mp3Key)?.let { return alreadyThere(base, it) }
        val mp3 = try {
            converter.toMp3(audio)
        } catch (e: IOException) {
            return put(vm, base, key, audio, vm.mimeType)
                .copy(note = "Saved in its original format because it could not be converted to MP3: ${e.message}")
        }
        return put(vm, base, mp3Key, mp3, "audio/mpeg")
    }

    private fun put(vm: Voicemail, base: FileResult, key: String, content: ByteArray, mimeType: String): FileResult {
        findIntact(key)?.let { return alreadyThere(base, it) }
        val upload = describe(vm, key, content, mimeType)
        val stored = archive.upload(upload)
        if (stored.size != content.size.toLong() || !stored.md5.equals(upload.md5, true)) {
            throw IOException("the copy in Drive does not match what was sent")
        }
        return base.copy(name = upload.name, drive = DriveResult.UPLOADED, driveId = stored.id)
    }

    /** A file only counts if Drive still holds exactly what this app uploaded. */
    private fun findIntact(key: String) =
        archive.find(key).firstOrNull { it.originalMd5.isNotEmpty() && it.md5.equals(it.originalMd5, true) }

    private fun alreadyThere(base: FileResult, f: ArchivedFile) =
        base.copy(name = f.name.ifBlank { base.name }, drive = DriveResult.ALREADY_THERE, driveId = f.id)

    private fun describe(vm: Voicemail, key: String, content: ByteArray, mimeType: String): Upload {
        val number = store.number(vm.id)?.takeIf { it.isNotBlank() } ?: "Unknown"
        val transcript = store.transcript(vm.id)?.takeIf { it.isNotBlank() }
        val safeNumber = number.replace(Regex("[^0-9A-Za-z+ ]"), "")
        return Upload(
            key = key,
            name = "${stamp(vm)} $safeNumber.${extension(mimeType)}",
            mimeType = mimeType,
            description = buildString {
                append("From: $number\nLength: ${vm.durationSeconds} seconds")
                if (transcript != null) append("\n\nTranscript:\n$transcript")
            },
            createdMillis = vm.dateMillis,
            audio = content,
        )
    }

    private fun stamp(vm: Voicemail) =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss").withZone(zone).format(Instant.ofEpochMilli(vm.dateMillis))

    private fun extension(mime: String) = when (mime.lowercase()) {
        "audio/amr", "audio/3gpp" -> "amr"
        "audio/amr-wb" -> "awb"
        in MP3_TYPES -> "mp3"
        "audio/wav", "audio/x-wav" -> "wav"
        "audio/mp4", "audio/m4a" -> "m4a"
        "audio/ogg", "audio/opus" -> "ogg"
        else -> "audio"
    }

    private companion object {
        val MP3_TYPES = setOf("audio/mpeg", "audio/mp3")
    }
}

fun md5(bytes: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
