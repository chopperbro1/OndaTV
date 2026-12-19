package com.ondatv

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.ondatv.data.settings.DialogueBoostFlag
import com.ondatv.ui.player.DialogueBoostProcessor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dialogue boost, driven through the real AudioProcessor interface the audio
 * sink uses: configure, flush, then queueInput/getOutput per buffer.
 *
 * Levels are chosen against the compressor's −18 dBFS threshold: the EQ tests
 * play below it so they measure the band emphasis alone, and the compressor
 * tests play well above it.
 */
class DialogueBoostTest {

    @Before
    fun setUp() {
        DialogueBoostFlag.enabled.set(false)
    }

    @After
    fun tearDown() {
        DialogueBoostFlag.enabled.set(false)
    }

    @Test
    fun `off by default, and off is bit-exact for 16-bit`() {
        assertFalse(DialogueBoostFlag.enabled.get())
        val input = int16(sine(1000.0, 0.9, 4800, channels = 2), channels = 2)
        val p = processor(C.ENCODING_PCM_16BIT, channels = 2)
        assertArrayEquals(bytes(input), bytes(process(p, input)))
    }

    @Test
    fun `off is bit-exact for float`() {
        // Includes values a 16-bit round trip would not preserve.
        val samples = sine(1000.0, 0.9, 4800, channels = 2).map { it + 1e-7f }.toFloatArray()
        val input = float32(samples)
        val p = processor(C.ENCODING_PCM_FLOAT, channels = 2)
        assertArrayEquals(bytes(input), bytes(process(p, input)))
    }

    @Test
    fun `on lifts the speech band relative to the bass`() {
        DialogueBoostFlag.enabled.set(true)
        val amplitude = 0.05 // about −26 dBFS, below the compressor
        val n = 48_000

        val midIn = sine(1000.0, amplitude, n)
        val midOut = readFloat(process(processor(C.ENCODING_PCM_FLOAT, 1), float32(midIn)))
        val bassIn = sine(80.0, amplitude, n)
        val bassOut = readFloat(process(processor(C.ENCODING_PCM_FLOAT, 1), float32(bassIn)))

        // Skip the first 100 ms, while the filters settle.
        val skip = 4800
        val midRatio = rms(midOut, skip) / rms(midIn, skip)
        val bassRatio = rms(bassOut, skip) / rms(bassIn, skip)

        // In the band the two paths sum back to (almost exactly) the input. Not
        // strictly at or above it: a high-pass and a low-pass in series are
        // below unity everywhere, by about 0.2% at 1 kHz — so the boost is
        // relative, mids held while the bass falls, as designed.
        assertTrue("1 kHz came out at $midRatio of its input", midRatio >= 0.99)
        assertTrue("80 Hz came out at $bassRatio of its input", bassRatio < 0.7)
        assertTrue("mid/bass ratio ${midRatio / bassRatio}", midRatio / bassRatio > 1.0)
    }

    @Test
    fun `a sustained loud tone comes back quieter and never clips`() {
        DialogueBoostFlag.enabled.set(true)
        val input = sine(1000.0, 0.99, 48_000, channels = 2)
        val out = readInt16(process(processor(C.ENCODING_PCM_16BIT, 2), int16(input, 2)))

        val skip = 4800
        val inRms = rms(input, skip) * 32768
        val outRms = rms(out.map { it.toFloat() }.toFloatArray(), skip)
        assertTrue("out $outRms vs in $inRms", outRms < inRms * 0.6)
        assertTrue("min ${out.minOrNull()} max ${out.maxOrNull()}", out.all { abs(it.toInt()) <= 32767 })
    }

    @Test
    fun `flush forgets a loud passage`() {
        DialogueBoostFlag.enabled.set(true)
        val loud = float32(sine(1000.0, 0.99, 48_000))
        // A quiet probe: silence would come back as silence whatever the gain.
        val probe = sine(1000.0, 0.05, 480)

        val used = processor(C.ENCODING_PCM_FLOAT, 1)
        process(used, loud)
        used.flush()
        val afterFlush = bytes(process(used, float32(probe)))

        val fresh = bytes(process(processor(C.ENCODING_PCM_FLOAT, 1), float32(probe)))
        // Identical to a processor that never heard the loud passage: no
        // residual gain reduction and no filter ringing carried over.
        assertArrayEquals(fresh, afterFlush)

        used.flush()
        val silence = readFloat(process(used, float32(FloatArray(480))))
        assertTrue(silence.all { it == 0f })
    }

    @Test
    fun `any channel count comes back the same size and encoding`() {
        DialogueBoostFlag.enabled.set(true)
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            for (channels in listOf(1, 2, 6)) {
                val p = DialogueBoostProcessor()
                val format = AudioFormat(48_000, channels, encoding)
                assertEquals(format, p.configure(format))
                p.flush()
                val samples = sine(440.0, 0.5, 4800, channels)
                val input = if (encoding == C.ENCODING_PCM_16BIT) int16(samples, channels) else float32(samples)
                val size = input.remaining()
                assertEquals("$channels ch, encoding $encoding", size, process(p, input).remaining())
            }
        }
    }

    @Test(expected = AudioProcessor.UnhandledAudioFormatException::class)
    fun `refuses encodings it cannot read`() {
        DialogueBoostProcessor().configure(AudioFormat(48_000, 2, C.ENCODING_PCM_24BIT))
    }

    @Test
    fun `low sample rates near or below low-pass cutoff stay stable and finite`() {
        DialogueBoostFlag.enabled.set(true)
        for (rate in listOf(8_000, 7_600, 4_000)) {
            val frames = rate / 4
            val samples = FloatArray(frames) { i -> (0.5 * sin(2 * PI * 400.0 * i / rate)).toFloat() }

            val pFloat = DialogueBoostProcessor().apply {
                configure(AudioFormat(rate, 1, C.ENCODING_PCM_FLOAT))
                flush()
            }
            val floatOut = readFloat(process(pFloat, float32(samples)))
            assertEquals(samples.size, floatOut.size)
            assertTrue("non-finite float output at $rate Hz", floatOut.all { it.isFinite() })
            assertTrue("diverged float output at $rate Hz", floatOut.all { abs(it) <= 2f })

            val pInt = DialogueBoostProcessor().apply {
                configure(AudioFormat(rate, 1, C.ENCODING_PCM_16BIT))
                flush()
            }
            val intOut = readInt16(process(pInt, int16(samples, 1)))
            assertEquals(samples.size, intOut.size)
            assertTrue("clamped int output at $rate Hz", intOut.all { abs(it.toInt()) <= 32767 })
        }
    }

    @Test
    fun `non-finite float input samples do not poison filter state`() {
        DialogueBoostFlag.enabled.set(true)
        val p = processor(C.ENCODING_PCM_FLOAT, channels = 1)
        val tail = sine(1000.0, 0.25, 2400)
        val input = floatArrayOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            0f,
        ) + tail

        val out = readFloat(process(p, float32(input)))
        assertEquals(input.size, out.size)
        assertTrue("output contains non-finite values", out.all { it.isFinite() })
        // Subsequent normal samples must still produce non-trivial audio.
        val tailRms = rms(out, skip = 200)
        assertTrue("expected normal audio after bad samples, got rms=$tailRms", tailRms > 0.05)
    }

    // --- helpers ---

    private fun processor(encoding: Int, channels: Int): DialogueBoostProcessor =
        DialogueBoostProcessor().apply {
            configure(AudioFormat(48_000, channels, encoding))
            flush()
        }

    /** Feeds [input] in 10 ms buffers, as the sink would, and collects the output. */
    private fun process(p: AudioProcessor, input: ByteBuffer): ByteBuffer {
        val all = ByteBuffer.allocate(input.remaining()).order(ByteOrder.LITTLE_ENDIAN)
        val chunk = 1920
        val src = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (src.hasRemaining()) {
            val slice = src.slice().order(ByteOrder.LITTLE_ENDIAN)
            slice.limit(minOf(chunk, src.remaining()))
            src.position(src.position() + slice.limit())
            p.queueInput(slice)
            assertFalse(slice.hasRemaining())
            all.put(p.output)
        }
        all.flip()
        return all
    }

    /** Interleaved: the same tone on every channel. */
    private fun sine(hz: Double, amplitude: Double, frames: Int, channels: Int = 1): FloatArray =
        FloatArray(frames * channels) { i ->
            (amplitude * sin(2 * PI * hz * (i / channels) / 48_000)).toFloat()
        }

    private fun int16(samples: FloatArray, channels: Int): ByteBuffer {
        val b = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        require(samples.size % channels == 0)
        samples.forEach { b.putShort((it * 32767).toInt().toShort()) }
        b.flip()
        return b
    }

    private fun float32(samples: FloatArray): ByteBuffer {
        val b = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { b.putFloat(it) }
        b.flip()
        return b
    }

    private fun bytes(b: ByteBuffer): ByteArray {
        val d = b.duplicate()
        return ByteArray(d.remaining()).also { d.get(it) }
    }

    private fun readFloat(b: ByteBuffer): FloatArray {
        val d = b.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(d.remaining() / 4) { d.getFloat() }
    }

    private fun readInt16(b: ByteBuffer): ShortArray {
        val d = b.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(d.remaining() / 2) { d.getShort() }
    }

    private fun rms(x: FloatArray, skip: Int): Double {
        var sum = 0.0
        for (i in skip until x.size) sum += x[i].toDouble() * x[i]
        return sqrt(sum / (x.size - skip))
    }
}
