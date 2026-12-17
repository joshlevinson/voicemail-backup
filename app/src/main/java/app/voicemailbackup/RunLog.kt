package app.voicemailbackup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Run(
    val id: String,
    val startedMillis: Long,
    val automatic: Boolean,
    val results: List<FileResult>,
    val problem: String?,
    val finished: Boolean,
)

/**
 * The history of backup runs, one JSON event per line. Events are only ever appended, so whatever
 * was recorded before a crash is still there afterwards.
 */
class RunLog(private val file: File) {

    /** Goes up on every change, so the screen knows to read again. */
    val version = MutableStateFlow(0)

    inner class Recorder internal constructor(private val id: String) {
        val results = LinkedHashMap<String, FileResult>()

        fun add(r: FileResult) {
            merge(results, r)
            append(JSONObject().put("type", "file").put("run", id).put("key", r.key).put("name", r.name)
                .put("seconds", r.durationSeconds).put("drive", r.drive.name).put("phone", r.phone.name)
                .putOpt("driveId", r.driveId).putOpt("error", r.error).putOpt("note", r.note))
        }

        fun finish(problem: String?) =
            append(JSONObject().put("type", "end").put("run", id).putOpt("problem", problem))
    }

    fun start(automatic: Boolean, now: Long = System.currentTimeMillis()): Recorder {
        val id = UUID.randomUUID().toString()
        append(JSONObject().put("type", "start").put("run", id).put("time", now).put("automatic", automatic))
        return Recorder(id)
    }

    /** Newest first. */
    @Synchronized
    fun read(): List<Run> {
        if (!file.exists()) return emptyList()
        class Building(val start: JSONObject) {
            val results = LinkedHashMap<String, FileResult>()
            var end: JSONObject? = null
        }
        val runs = LinkedHashMap<String, Building>()
        file.forEachLine { line ->
            // A line can be cut off if the phone loses power while writing. Skip it and keep the rest.
            runCatching {
                val o = JSONObject(line)
                val id = o.getString("run")
                when (o.getString("type")) {
                    "start" -> runs[id] = Building(o)
                    "file" -> runs[id]?.let { merge(it.results, parse(o)) }
                    "end" -> runs[id]?.end = o
                }
            }
        }
        return runs.map { (id, b) ->
            Run(id, b.start.getLong("time"), b.start.getBoolean("automatic"), b.results.values.toList(),
                b.end?.text("problem"), b.end != null)
        }.reversed()
    }

    @Synchronized
    private fun append(event: JSONObject) {
        // The newline goes first so a line that was cut off can't swallow this one.
        file.appendText("\n$event")
        version.value++
    }

    private fun parse(o: JSONObject) = FileResult(
        o.getString("key"), o.getString("name"), o.getLong("seconds"),
        DriveResult.valueOf(o.getString("drive")), PhoneResult.valueOf(o.getString("phone")),
        o.text("driveId"), o.text("error"), o.text("note"),
    )

    private fun JSONObject.text(name: String) = if (has(name)) getString(name) else null

    companion object {
        @Volatile private var instance: RunLog? = null

        fun get(context: Context): RunLog = instance ?: synchronized(this) {
            instance ?: RunLog(File(context.filesDir, "runs.jsonl")).also { instance = it }
        }

        /** A run restarts if the sign-in expires partway. Something uploaded before that still counts as uploaded. */
        private fun merge(into: MutableMap<String, FileResult>, r: FileResult) {
            val earlier = into[r.key]
            into[r.key] =
                if (earlier?.drive == DriveResult.UPLOADED && r.drive == DriveResult.ALREADY_THERE) r.copy(drive = DriveResult.UPLOADED)
                else r
        }
    }
}
