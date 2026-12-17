package app.voicemailbackup

import de.sciss.jump3r.mp3.*
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Mono MP3 at 48 kbps and 16 kHz, using jump3r (LAME in Java). Phone audio is 8 kHz, but MP3 at 8 kHz
 * is an unofficial extension that some players can't open.
 *
 * This sets up LAME by hand because jump3r's own LameEncoder class needs javax.sound, which Android lacks.
 */
object Mp3Encoder {
    private const val KBPS = 48
    private const val RATE = 16_000
    private const val FRAME_BYTES = 72 * KBPS * 1000 / RATE
    private const val FRAME_SAMPLES = 576

    fun encode(samples: ShortArray, sampleRate: Int): ByteArray {
        val lame = Lame()
        val gain = GainAnalysis(); val bits = BitStream(); val presets = Presets(); val quantizePvt = QuantizePVT()
        val quantize = Quantize(); val vbr = VBRTag(); val version = Version(); val id3 = ID3Tag()
        val reservoir = Reservoir(); val takehiro = Takehiro(); val mpg = MPGLib(); val intf = Interface(); val common = Common()
        lame.setModules(gain, bits, presets, quantizePvt, quantize, vbr, version, id3, mpg)
        bits.setModules(gain, mpg, version, vbr)
        id3.setModules(bits, version)
        presets.setModules(lame)
        quantize.setModules(bits, reservoir, quantizePvt, takehiro)
        quantizePvt.setModules(takehiro, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        takehiro.setModules(quantizePvt)
        vbr.setModules(lame, bits, version)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        val flags = lame.lame_init()
        flags.num_channels = 1
        flags.in_samplerate = sampleRate
        flags.out_samplerate = RATE
        flags.mode = MPEGMode.MONO
        flags.brate = KBPS
        flags.quality = 3
        flags.bWriteVbrTag = false
        id3.id3tag_init(flags)
        flags.write_id3tag_automatic = false
        if (lame.lame_init_params(flags) < 0) throw IOException("the MP3 encoder rejected $sampleRate Hz audio")

        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        fun write(n: Int) {
            if (n < 0) throw IOException("MP3 encoder error $n")
            out.write(buffer, 0, n)
        }
        for (start in samples.indices step CHUNK) {
            val n = minOf(CHUNK, samples.size - start)
            val chunk = IntArray(n) { samples[start + it].toInt() shl 16 }
            write(lame.lame_encode_buffer_int(flags, chunk, chunk, n, buffer, 0, buffer.size))
        }
        write(lame.lame_encode_flush(flags, buffer, 0, buffer.size))
        lame.lame_close(flags)
        return out.toByteArray()
    }

    /** Length of an MP3 made by [encode]. Throws if any frame is missing or damaged. */
    fun durationMs(mp3: ByteArray): Long {
        var pos = 0
        var frames = 0L
        while (pos < mp3.size) {
            val ok = pos + FRAME_BYTES <= mp3.size && mp3[pos] == 0xFF.toByte() && (mp3[pos + 1].toInt() and 0xE0) == 0xE0
            if (!ok) throw IOException("the MP3 is damaged at byte $pos")
            pos += FRAME_BYTES
            frames++
        }
        return frames * FRAME_SAMPLES * 1000 / RATE
    }

    private const val CHUNK = 4096
}
