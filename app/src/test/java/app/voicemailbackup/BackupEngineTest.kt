package app.voicemailbackup

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

class BackupEngineTest {
    private val audio = "#!AMR\nhello".toByteArray()
    private fun vm(id: Long, played: Boolean = true, hasAudio: Boolean = true, deleted: Boolean = false) =
        Voicemail(id, 1_700_000_000_000 + id * 1000, 12, "audio/amr", hasAudio, played, deleted)

    private inner class Phone(vararg val messages: Voicemail) : VoicemailStore {
        val deleted = mutableListOf<Long>()
        var read: (Long) -> ByteArray = { audio + it.toByte() }
        override fun list() = messages.toList()
        override fun readAudio(id: Long) = read(id)
        override fun number(id: Long): String? = "+15550100"
        override fun transcript(id: Long): String? = "call me, number=5"
        override fun delete(id: Long) { deleted += id }
    }

    private class Drive : Archive {
        val stored = mutableMapOf<String, MutableList<ArchivedFile>>()
        val uploads = mutableListOf<Upload>()
        var reply: (Upload) -> ArchivedFile = { ArchivedFile(it.audio.size.toLong(), it.md5, originalMd5 = it.md5) }
        override fun find(key: String) = stored[key].orEmpty()
        override fun upload(upload: Upload) = reply(upload).also {
            uploads += upload
            stored.getOrPut(upload.key) { mutableListOf() } += it
        }
    }

    private val mp3 = AudioConverter { "mp3".toByteArray() + it }
    private var converter = mp3
    private val all = Options(deleteAfterUpload = true, keepUnplayed = false)
    private fun run(p: Phone, d: Drive, o: Options = all) =
        mutableListOf<FileResult>().also { out -> BackupEngine(p, d, converter, ZoneOffset.UTC).run(o) { out += it } }

    @Test fun `uploads then deletes`() {
        val p = Phone(vm(1), vm(2)); val d = Drive()
        val r = run(p, d)
        assertTrue(r.all { it.drive == DriveResult.UPLOADED && it.phone == PhoneResult.DELETED && it.error == null })
        assertEquals(listOf(1L, 2L), p.deleted)
        assertEquals("2023-11-14 22.13.21 +15550100.mp3", r[0].name)
        assertEquals("audio/mpeg", d.uploads[0].mimeType)
        assertTrue(d.uploads[0].audio.decodeToString().startsWith("mp3"))
        assertEquals(r[0].name, d.uploads[0].name)
        assertTrue(d.uploads[0].description.contains("call me, number=5"))
    }

    @Test fun `failed upload is never deleted and does not block others`() {
        val p = Phone(vm(1), vm(2)); val d = Drive()
        val ok = d.reply
        d.reply = { if (it.createdMillis == vm(1).dateMillis) throw IOException("offline") else ok(it) }
        val r = run(p, d)
        assertEquals(listOf(2L), p.deleted)
        assertEquals(DriveResult.FAILED to "offline", r[0].drive to r[0].error)
        assertEquals(PhoneResult.KEPT, r[0].phone)
    }

    @Test fun `wrong checksum or size is never deleted`() {
        for (bad in listOf<(Upload) -> ArchivedFile>({ ArchivedFile(it.audio.size.toLong(), "bad") }, { ArchivedFile(1, md5(it.audio)) })) {
            val p = Phone(vm(1)); val d = Drive().apply { reply = bad }
            assertEquals(DriveResult.FAILED, run(p, d).single().drive); assertTrue(p.deleted.isEmpty())
        }
    }

    @Test fun `empty or unreadable audio is not uploaded or deleted`() {
        val p = Phone(vm(1), vm(2)); val d = Drive()
        p.read = { if (it == 1L) ByteArray(0) else throw IOException("gone") }
        assertTrue(run(p, d).all { it.drive == DriveResult.FAILED && it.error != null })
        assertTrue(p.deleted.isEmpty()); assertTrue(d.uploads.isEmpty())
    }

    @Test fun `existing copy is not uploaded twice but is deleted from phone`() {
        val p = Phone(vm(1)); val d = Drive()
        assertEquals(PhoneResult.KEPT, run(p, d, all.copy(deleteAfterUpload = false)).single().phone)
        assertTrue(p.deleted.isEmpty())
        val r = run(p, d).single()
        assertEquals(1, d.uploads.size); assertEquals(DriveResult.ALREADY_THERE, r.drive); assertEquals(listOf(1L), p.deleted)
    }

    @Test fun `damaged existing copy is replaced before deleting`() {
        val p = Phone(vm(1)); val d = Drive()
        d.stored["${vm(1).dateMillis}-${md5(p.readAudio(1))}-mp3"] = mutableListOf(ArchivedFile(3, "bad", originalMd5 = "good"))
        assertEquals(DriveResult.UPLOADED, run(p, d).single().drive); assertEquals(listOf(1L), p.deleted)
    }

    @Test fun `uploads the original when conversion fails`() {
        converter = AudioConverter { throw IOException("bad frame") }
        val p = Phone(vm(1)); val d = Drive()
        val r = run(p, d, all.copy(deleteAfterUpload = false)).single()
        assertEquals("2023-11-14 22.13.21 +15550100.amr", r.name); assertArrayEquals(p.readAudio(1), d.uploads[0].audio)
        assertTrue(r.note!!.contains("bad frame")); assertNull(r.error)
        assertEquals(DriveResult.ALREADY_THERE, run(p, d).single().drive)
        assertEquals(1, d.uploads.size); assertEquals(listOf(1L), p.deleted)
    }

    @Test fun `older AMR backup is followed by an MP3`() {
        val p = Phone(vm(1)); val d = Drive()
        d.stored["${vm(1).dateMillis}-${md5(p.readAudio(1))}"] = mutableListOf(ArchivedFile(10, "x"))
        assertEquals(DriveResult.UPLOADED, run(p, d).single().drive)
    }

    @Test fun `unplayed voicemail is uploaded but kept`() {
        val p = Phone(vm(1, played = false), vm(2)); val d = Drive()
        val r = run(p, d, all.copy(keepUnplayed = true))
        assertEquals(2, d.uploads.size); assertEquals(PhoneResult.KEPT_UNPLAYED, r[0].phone); assertEquals(listOf(2L), p.deleted)
    }

    @Test fun `failed delete still shows the upload`() {
        val p = object : VoicemailStore by Phone(vm(1)) { override fun delete(id: Long) = throw IOException("denied") }
        val out = mutableListOf<FileResult>()
        BackupEngine(p, Drive(), mp3, ZoneOffset.UTC).run(all) { out += it }
        assertEquals(DriveResult.UPLOADED, out[0].drive); assertEquals(PhoneResult.DELETE_FAILED, out[0].phone)
        assertEquals("denied", out[0].error)
    }

    @Test fun `skips deleted and not yet downloaded voicemails`() {
        val p = Phone(vm(1, deleted = true), vm(2, hasAudio = false)); val d = Drive()
        assertEquals(DriveResult.NO_AUDIO_YET, run(p, d).single().drive)
        assertTrue(d.uploads.isEmpty()); assertTrue(p.deleted.isEmpty())
    }

    @Test fun `progress counts only voicemails still on the phone`() {
        val seen = mutableListOf<Pair<Int, Int>>()
        BackupEngine(Phone(vm(1, deleted = true), vm(2, hasAudio = false), vm(3)), Drive(), mp3, ZoneOffset.UTC)
            .run(all, { i, n -> seen += i to n }) {}
        assertEquals(listOf(1 to 2, 2 to 2), seen)
    }

    @Test fun `rejected token stops the run without deleting`() {
        val p = Phone(vm(1)); val d = Drive().apply { reply = { throw TokenRejectedException() } }
        assertThrows(TokenRejectedException::class.java) { run(p, d) }
        assertTrue(p.deleted.isEmpty())
    }
}
