package app.voicemailbackup

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RunLogTest {
    @get:Rule val dir = TemporaryFolder()
    private val file by lazy { File(dir.root, "runs.jsonl") }
    private val up = FileResult("k1", "a, \"b\"\n.amr", 62, DriveResult.UPLOADED, PhoneResult.DELETED, "id1")

    @Test fun `saves runs newest first and reads them after a restart`() {
        val bad = FileResult("k2", "c", 1, DriveResult.FAILED, PhoneResult.KEPT, error = "offline")
        RunLog(file).apply {
            start(false, 10).apply { add(up); add(bad); finish(null) }
            start(true, 20).finish("No root access.")
        }
        val (second, first) = RunLog(file).read()
        assertEquals(listOf(up, bad), first.results)
        assertTrue(first.finished); assertFalse(first.automatic); assertNull(first.problem)
        assertEquals("No root access.", second.problem); assertTrue(second.automatic)
    }

    @Test fun `interrupted run keeps its files`() {
        RunLog(file).start(false, 10).add(up)
        file.appendText("\n{\"type\":\"file\",\"ru")
        RunLog(file).start(false, 20).finish(null)
        val (newer, cut) = RunLog(file).read()
        assertTrue(newer.finished)
        assertEquals(listOf(up), cut.results); assertFalse(cut.finished)
        assertNotNull(problem(cut, active = false)); assertNull(problem(cut, active = true))
    }

    @Test fun `upload still counts after the sign-in restarts the run`() {
        RunLog(file).start(false).apply {
            add(up.copy(phone = PhoneResult.KEPT)); add(up.copy(drive = DriveResult.ALREADY_THERE)); finish(null)
        }
        assertEquals(listOf(up), RunLog(file).read().single().results)
    }

    @Test fun `no history`() = assertTrue(RunLog(file).read().isEmpty())

    @Test fun `summaries`() {
        fun run(vararg r: FileResult, problem: String? = null) = Run("r", 0, false, r.toList(), problem, true)
        assertEquals("1 uploaded, 1 deleted from phone", summary(run(up), false))
        assertEquals("Nothing new to upload", summary(run(up.copy(drive = DriveResult.ALREADY_THERE, phone = PhoneResult.KEPT)), false))
        assertEquals("No voicemails on the phone", summary(run(), false))
        assertEquals("Did not finish", summary(run(problem = "x"), false))
        assertEquals("1:02", lengthText(up.durationSeconds))
    }
}
