package app.voicemailbackup

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import kotlin.math.PI
import kotlin.math.sin

class Mp3EncoderTest {
    private fun tone(seconds: Int) = ShortArray(8000 * seconds) { (sin(2 * PI * 440 * it / 8000) * 12000).toInt().toShort() }

    @Test fun `mp3 covers the whole recording`() {
        for (s in listOf(1, 7, 180)) {
            val mp3 = Mp3Encoder.encode(tone(s), 8000)
            assertTrue(Mp3Encoder.durationMs(mp3) in s * 1000L..s * 1000L + 250)
            if (s == 7) File("build/tone.mp3").writeBytes(mp3)
        }
    }

    @Test fun `damage is noticed`() {
        val mp3 = Mp3Encoder.encode(tone(1), 8000)
        assertThrows(IOException::class.java) { Mp3Encoder.durationMs(mp3.copyOf(mp3.size - 5)) }
    }

    @Test fun `amr length`() {
        assertEquals(40L, amrDurationMs("#!AMR\n".toByteArray() + ByteArray(32) { if (it == 0) 0x3C else 0 } + ByteArray(32) { if (it == 0) 0x3C else 0 }))
        assertNull(amrDurationMs("RIFF....".toByteArray()))
    }
}
