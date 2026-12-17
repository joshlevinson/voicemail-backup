package app.voicemailbackup

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteOrder

fun interface AudioConverter {
    /** Throws IOException unless the result is complete. */
    fun toMp3(audio: ByteArray): ByteArray
}

/** Decodes with Android's built-in decoders and encodes with LAME. */
class Mp3Converter : AudioConverter {

    private class Pcm(val samples: ShortArray, val sampleRate: Int)

    override fun toMp3(audio: ByteArray): ByteArray {
        try {
            val pcm = decode(audio)
            val decodedMs = pcm.samples.size * 1000L / pcm.sampleRate
            val expectedMs = amrDurationMs(audio)
            if (decodedMs == 0L) throw IOException("no audio was decoded")
            if (expectedMs != null && decodedMs < expectedMs - 100) {
                throw IOException("only $decodedMs of $expectedMs ms could be decoded")
            }
            val mp3 = Mp3Encoder.encode(pcm.samples, pcm.sampleRate)
            val mp3Ms = Mp3Encoder.durationMs(mp3)
            if (mp3Ms < decodedMs) throw IOException("the MP3 has only $mp3Ms of $decodedMs ms")
            return mp3
        } catch (e: RuntimeException) { // MediaCodec and LAME report bad input this way.
            throw IOException("could not convert to MP3: $e", e)
        }
    }

    private fun decode(audio: ByteArray): Pcm {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(Bytes(audio))
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("no audio found")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            val out = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o >= 0) {
                    idle = 0
                    val chunk = ByteArray(info.size)
                    codec.getOutputBuffer(o)!!.apply { position(info.offset) }.get(chunk)
                    out.write(chunk)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (o == MediaCodec.INFO_TRY_AGAIN_LATER && ++idle > 500) {
                    throw IOException("the audio decoder stopped responding")
                }
            }

            val output = codec.outputFormat
            val encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else AudioFormat.ENCODING_PCM_16BIT
            if (encoding != AudioFormat.ENCODING_PCM_16BIT) throw IOException("unsupported decoder output $encoding")
            val shorts = java.nio.ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
            val all = ShortArray(shorts.remaining()).also { shorts.get(it) }
            val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val mono = if (channels == 1) all else ShortArray(all.size / channels) { f ->
                ((0 until channels).sumOf { all[f * channels + it].toInt() } / channels).toShort()
            }
            return Pcm(mono, output.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private class Bytes(private val data: ByteArray) : MediaDataSource() {
        override fun getSize() = data.size.toLong()
        override fun close() {}
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(size, data.size - position.toInt())
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}

/** Length of an AMR narrowband file, counted from its 20 ms frames. Null if it is another format. */
fun amrDurationMs(audio: ByteArray): Long? {
    val header = "#!AMR\n".toByteArray()
    if (audio.size < header.size || !audio.copyOf(header.size).contentEquals(header)) return null
    val sizes = intArrayOf(13, 14, 16, 18, 20, 21, 27, 32, 6)
    var pos = header.size
    var frames = 0L
    while (pos < audio.size) {
        val size = sizes.getOrElse((audio[pos].toInt() shr 3) and 0x0F) { 1 }
        if (pos + size > audio.size) break
        pos += size
        frames++
    }
    return frames * 20
}
