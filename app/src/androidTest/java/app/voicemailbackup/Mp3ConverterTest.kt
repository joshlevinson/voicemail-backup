package app.voicemailbackup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Runs on a phone, because decoding AMR needs Android's own decoder. */
@RunWith(AndroidJUnit4::class)
class Mp3ConverterTest {
    private val i = InstrumentationRegistry.getInstrumentation()

    @Test fun convertsWholeAmr() {
        val amr = i.context.assets.open("tone.amr").readBytes()
        val mp3 = Mp3Converter().toMp3(amr)
        File(i.targetContext.cacheDir, "test.mp3").writeBytes(mp3)
        assertTrue(Mp3Encoder.durationMs(mp3) >= amrDurationMs(amr)!!)
    }

    @Test fun rejectsRubbish() {
        assertThrows(IOException::class.java) { Mp3Converter().toMp3(ByteArray(500) { 7 }) }
    }
}
