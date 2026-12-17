package app.voicemailbackup

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RootVoicemailStoreTest {
    private val ran = mutableListOf<String>()
    private fun store(uid: String = "2000", reply: (String) -> Pair<String, String>) = RootVoicemailStore({ user, cmd ->
        ran += "$user $cmd"
        val (out, err) = if (cmd == "id -u") "$uid\n" to "" else reply(cmd)
        CommandOutput(0, out.toByteArray(), err)
    }, "/data/app/x==/base.apk")

    @Test fun `parses rows as printed by the phone`() {
        val list = store { "Row: 0 _id=4446, date=1796852280000, duration=177, mime_type=audio/amr, has_content=1, is_read=0, deleted=0\n" +
            "Row: 1 _id=9, date=5, duration=NULL, mime_type=NULL, has_content=0, is_read=1, deleted=1\n" to "" }.list()
        assertEquals(Voicemail(4446, 1796852280000, 177, "audio/amr", true, false, false), list[0])
        assertEquals(Voicemail(9, 5, 0, "application/octet-stream", false, true, true), list[1])
    }

    @Test fun `empty inbox`() = assertTrue(store { "No result found.\n" to "" }.list().isEmpty())

    @Test fun `error text means failure even with exit code 0`() {
        val s = store { "" to "Error while accessing provider:com.android.voicemail\njava.io.FileNotFoundException" }
        assertThrows(IOException::class.java) { s.readAudio(1) }
        assertThrows(IOException::class.java) { s.list() }
    }

    @Test fun `no root`() {
        assertThrows(RootUnavailableException::class.java) { store(uid = "10300") { "" to "" }.list() }
    }

    @Test fun `transcript keeps newlines and commas`() =
        assertEquals("hi, number=5\nbye", store { "Row: 0 transcription=hi, number=5\nbye\n" to "" }.transcript(1))

    @Test fun `null transcript`() = assertNull(store { "Row: 0 transcription=NULL\n" to "" }.transcript(1))

    @Test fun `delete checks the result`() {
        store { if ("query" in it) "Row: 0 deleted=1\n" to "" else "" to "" }.delete(7)
        assertTrue(ran.contains("1000 CLASSPATH='/data/app/x==/base.apk' app_process / app.voicemailbackup.VoicemailDeleter 7"))
        store { if ("query" in it) "No result found.\n" to "" else "" to "" }.delete(7)
        assertThrows(IOException::class.java) { store { if ("query" in it) "Row: 0 deleted=0\n" to "" else "" to "" }.delete(7) }
    }
}
