package app.voicemailbackup

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID

/** Uses the drive.file scope, so it can only see files this app created. */
class DriveArchive(
    private val token: String,
    private val baseUrl: String = "https://www.googleapis.com",
) : Archive {

    private val folderId: String by lazy { findFolder() ?: createFolder() }

    override fun find(key: String): List<ArchivedFile> {
        val files = search("appProperties has { key='voicemailKey' and value='$key' } and trashed=false")
        return (0 until files.length()).map { archived(files.getJSONObject(it)) }
    }

    /** Email address of the Google account the token belongs to. */
    fun accountEmail(): String =
        request("GET", "/drive/v3/about?fields=user(emailAddress)").getJSONObject("user").getString("emailAddress")

    override fun upload(upload: Upload): ArchivedFile {
        val meta = JSONObject()
            .put("name", upload.name)
            .put("parents", JSONArray().put(folderId))
            .put("mimeType", upload.mimeType)
            .put("description", upload.description)
            .put("createdTime", Instant.ofEpochMilli(upload.createdMillis).toString())
            .put("appProperties", JSONObject().put("voicemailKey", upload.key).put("contentMd5", upload.md5))
        val boundary = "vm-${UUID.randomUUID()}"
        val body = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n" +
            "--$boundary\r\nContent-Type: ${upload.mimeType}\r\n\r\n").toByteArray() +
            upload.audio + "\r\n--$boundary--\r\n".toByteArray()
        return archived(
            request("POST", "/upload/drive/v3/files?uploadType=multipart&fields=id,size,md5Checksum",
                "multipart/related; boundary=$boundary", body)
        )
    }

    private fun findFolder(): String? =
        search("appProperties has { key='voicemailFolder' and value='1' } and trashed=false")
            .optJSONObject(0)?.getString("id")

    private fun createFolder(): String {
        val meta = JSONObject()
            .put("name", "Voicemail Backup")
            .put("mimeType", "application/vnd.google-apps.folder")
            .put("appProperties", JSONObject().put("voicemailFolder", "1"))
        return request("POST", "/drive/v3/files?fields=id", "application/json; charset=UTF-8",
            meta.toString().toByteArray()).getString("id")
    }

    private fun search(query: String): JSONArray =
        request("GET", "/drive/v3/files?fields=files(id,name,size,md5Checksum,appProperties)&q=" + URLEncoder.encode(query, "UTF-8"))
            .getJSONArray("files")

    private fun archived(o: JSONObject) =
        ArchivedFile(size = o.optString("size").toLongOrNull() ?: -1, md5 = o.optString("md5Checksum"),
            id = o.optString("id"), name = o.optString("name"),
            originalMd5 = o.optJSONObject("appProperties")?.optString("contentMd5").orEmpty())

    private fun request(method: String, path: String, contentType: String? = null, body: ByteArray? = null): JSONObject {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 30_000
            c.readTimeout = 60_000
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code == 401) throw TokenRejectedException()
            if (code !in 200..299) {
                val text = c.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                val reason = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrNull()
                throw IOException("Google Drive error $code${reason?.let { ": $it" } ?: ""}")
            }
            val text = c.inputStream.use { it.readBytes().decodeToString() }
            return runCatching { JSONObject(text) }.getOrElse { throw IOException("Google Drive sent an unreadable reply") }
        } finally {
            c.disconnect()
        }
    }
}
