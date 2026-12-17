package app.voicemailbackup

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DriveArchiveTest {
    private val server = MockWebServer().apply { start() }
    private val drive = DriveArchive("tok", server.url("/").toString().removeSuffix("/"))
    private fun reply(body: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    private val up = Upload("k", "n.amr", "audio/amr", "line1\n\"q\"", 0, byteArrayOf(1, 2, 3))
    @After fun stop() = server.shutdown()

    @Test fun `creates folder once and uploads`() {
        reply("""{"files":[]}"""); reply("""{"id":"F"}""")
        reply("""{"id":"a","size":"3","md5Checksum":"m"}"""); reply("""{"id":"b","size":"3","md5Checksum":"m"}""")
        assertEquals(ArchivedFile(3, "m", "a"), drive.upload(up))
        drive.upload(up)
        assertEquals(4, server.requestCount)
        server.takeRequest(); server.takeRequest()
        val r = server.takeRequest()
        assertEquals("Bearer tok", r.getHeader("Authorization"))
        val body = r.body.readByteString()
        assertTrue(body.utf8().contains("\"parents\":[\"F\"]"))
        assertTrue(body.utf8().contains("\"contentMd5\":\"${up.md5}\""))
        assertTrue(body.indexOf(byteArrayOf(1, 2, 3)) > 0)
    }

    @Test fun `search ignores trash and reads results`() {
        reply("""{"files":[{"id":"a","name":"n","size":"3","md5Checksum":"m","appProperties":{"contentMd5":"c"}}]}""")
        assertEquals(listOf(ArchivedFile(3, "m", "a", "n", "c")), drive.find("k"))
        val q = server.takeRequest().requestUrl!!.queryParameter("q")!!
        assertTrue(q.contains("value='k'") && q.contains("trashed=false"))
    }

    @Test fun `missing checksum cannot match`() {
        reply("""{"files":[{"id":"a"}]}""")
        assertEquals(listOf(ArchivedFile(-1, "", "a")), drive.find("k"))
    }

    @Test fun `reads account email`() {
        reply("""{"user":{"emailAddress":"a@example.com"}}""")
        assertEquals("a@example.com", drive.accountEmail())
    }

    @Test fun `revoke sends token and accepts an expired one`() {
        val url = server.url("/revoke").toString()
        reply("{}"); DriveAuth.revoke("a/b", url)
        assertEquals("token=a%2Fb", server.takeRequest().body.readUtf8())
        reply("{}", 400); DriveAuth.revoke("x", url)
        reply("{}", 503); assertThrows(IOException::class.java) { DriveAuth.revoke("x", url) }
    }

    @Test fun `errors`() {
        reply("""{"error":{"message":"Quota full"}}""", 403)
        assertTrue(assertThrows(IOException::class.java) { drive.find("k") }.message!!.contains("Quota full"))
        reply("", 401)
        assertThrows(TokenRejectedException::class.java) { drive.find("k") }
    }
}
