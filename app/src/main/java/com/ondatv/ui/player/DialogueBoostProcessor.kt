package com.ondatv.ui.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.ondatv.data.settings.DialogueBoostFlag
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Dialogue boost: makes speech easier to follow against music and effects.
 *
 * Two stages, both deliberately gentle:
 *
 * 1. **Parallel mid-band emphasis.** A band-passed copy of the signal (the
 *    speech band, 250 Hz–3.8 kHz) is mixed back over the dry signal as
 *    `(1 - MIX) * x + MIX * bandpass(x)`. Parallel rather than a plain
 *    band-pass or a peaking EQ because the two path gains sum to one: in the
 *    band the output is the input, and outside it the output falls to about
 *    `1 - MIX`. So the boost is relative — voices stand roughly 5 dB above
 *    rumble and hiss — and the processor never adds level of its own, which
 *    a peaking EQ would, on content that is already mastered to full scale.
 *    The dry path also keeps the bass and the air in the mix: a band-pass on
 *    its own sounds like a telephone, which is not what anyone switched on.
 * 2. **Downward compressor** on the mixed signal: loud passages (the
 *    explosion, the score swelling) come down towards the dialogue, which is
 *    the other half of "I can't hear what they're saying". There is **no
 *    make-up gain**: the stage only ever attenuates, so it cannot push a
 *    signal into clipping, and the viewer's remote stays the volume control.
 *
 * The compressor's envelope follows the loudest channel of each frame rather
 * than each channel on its own. Per-channel gain would turn down only the
 * side an effect came from, shifting the whole stereo (or 5.1) image towards
 * the quiet side — dialogue in the centre channel would wander. One gain for
 * every channel keeps the image where the mix put it.
 *
 * The processor only ever sees PCM: a compressed bitstream passed through to
 * a soundbar or receiver has no samples to process. So when dialogue boost is
 * enabled, the player's audio sink is built without passthrough (see
 * `PlayerViewModel`), and AC-3, E-AC-3 and DTS streams are decoded on the
 * device to PCM and reach this processor. When the setting is off, the player
 * builds the default sink, which allows passthrough again.
 *
 * Live toggle: `DialogueBoostFlag.enabled` is read on every buffer, so
 * flipping it changes playback on the next buffer without rebuilding the
 * player. For that the processor stays active (in the sink's chain) even
 * while off; off is a bit-exact copy, not "roughly the same", so it costs a
 * memcpy and nothing audible. With boost enabled the sink decodes, so turning
 * it off mid-playback bypasses the processor and turning it back on resumes
 * the effect. A sink built while the setting was off may still pass
 * compressed formats through to the hardware; for those, turning it on takes
 * effect from the next playback.
 */
@OptIn(UnstableApi::class)
class DialogueBoostProcessor : BaseAudioProcessor() {

    // Coefficients and state for the current input format. Set where the
    // format takes effect, in onFlush: BaseAudioProcessor keeps a configured
    // format pending until the next flush, and buffers of the old format can
    // still arrive in between.
    private var sampleRate = 0
    private var channelCount = 0
    private var hp = Biquad.IDENTITY
    private var lp = Biquad.IDENTITY

    /** Per channel: x1, x2, y1, y2 of the high-pass, then the same for the low-pass. */
    private var filterState = FloatArray(0)
    private var frame = FloatArray(0)
    private var envelope = 0f
    private var attackCoef = 0f
    private var releaseCoef = 0f

    /** What [enabled] read on the previous buffer, to notice it being switched on. */
    private var wasEnabled = false

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining).order(ByteOrder.LITTLE_ENDIAN)

        // The flag is checked every buffer. channelCount is zero only before
        // the first flush — a state the sink's lifecycle never lets reach
        // queueInput — but the frame loop below would spin forever on it, so
        // it routes through the bypass instead.
        val on = DialogueBoostFlag.enabled.get() && channelCount > 0
        if (!on) {
            wasEnabled = false
            output.put(inputBuffer)
            output.flip()
            return
        }
        // The filters stood still while off; their memory is of audio long
        // gone, and resuming from it would click.
        if (!wasEnabled) resetState()
        wasEnabled = true

        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (float) 4 else 2
        val channels = channelCount
        var pos = inputBuffer.position()
        val end = inputBuffer.limit()
        while (pos + bytesPerSample * channels <= end) {
            var peak = 0f
            for (ch in 0 until channels) {
                val x = if (float) {
                    val raw = Float.fromBits(readIntLe(inputBuffer, pos))
                    if (raw.isFinite()) raw else 0f
                } else {
                    readShortLe(inputBuffer, pos) / 32768f
                }
                pos += bytesPerSample
                val mixed = (1f - MIX) * x + MIX * bandpass(ch, x)
                frame[ch] = mixed
                val level = abs(mixed)
                if (level > peak) peak = level
            }
            val coef = if (peak > envelope) attackCoef else releaseCoef
            envelope = coef * envelope + (1f - coef) * peak
            val gain = if (envelope > THRESHOLD) {
                (THRESHOLD / envelope).pow(1f - 1f / RATIO)
            } else {
                1f
            }
            for (ch in 0 until channels) {
                val y = frame[ch] * gain
                if (float) {
                    output.putFloat(if (y.isFinite()) y else 0f)
                } else {
                    // The path gains sum to one, but that holds for steady
                    // tones, not transients: the band-pass rings, and on a
                    // near-full-scale onset the mix overshoots full scale for
                    // the first millisecond, before the compressor's 10 ms
                    // attack has caught up. Clamp rather than wrap, and
                    // symmetrically, so the two halves of a wave clip alike.
                    val sample = if (y.isFinite()) {
                        (y * 32768f).roundToInt().coerceIn(-32767, 32767).toShort()
                    } else {
                        0
                    }
                    output.putShort(sample)
                }
            }
        }
        // A trailing partial frame cannot happen with a well-formed buffer;
        // if it did, it is passed on untouched rather than dropped.
        while (pos < end) {
            output.put(inputBuffer.get(pos))
            pos++
        }
        inputBuffer.position(end)
        output.flip()
    }

    override fun onFlush() {
        val format = inputAudioFormat
        if (format.sampleRate != sampleRate || format.channelCount != channelCount) {
            sampleRate = format.sampleRate
            channelCount = format.channelCount
            if (sampleRate > 0 && channelCount > 0) {
                hp = Biquad.highPass(HIGH_PASS_HZ, sampleRate)
                lp = Biquad.lowPass(LOW_PASS_HZ, sampleRate)
                attackCoef = exp(-1.0 / (ATTACK_S * sampleRate)).toFloat()
                releaseCoef = exp(-1.0 / (RELEASE_S * sampleRate)).toFloat()
            }
            filterState = FloatArray(channelCount.coerceAtLeast(0) * 8)
            frame = FloatArray(channelCount.coerceAtLeast(0))
        }
        resetState()
    }

    override fun onReset() {
        sampleRate = 0
        channelCount = 0
        filterState = FloatArray(0)
        frame = FloatArray(0)
        envelope = 0f
        wasEnabled = false
    }

    private fun resetState() {
        filterState.fill(0f)
        envelope = 0f
    }

    /** High-pass then low-pass, Direct Form I, state kept per channel. */
    private fun bandpass(ch: Int, x: Float): Float {
        val s = filterState
        val i = ch * 8
        val h = hp.b0 * x + hp.b1 * s[i] + hp.b2 * s[i + 1] - hp.a1 * s[i + 2] - hp.a2 * s[i + 3]
        s[i + 1] = s[i]; s[i] = x
        s[i + 3] = s[i + 2]; s[i + 2] = h
        val l = lp.b0 * h + lp.b1 * s[i + 4] + lp.b2 * s[i + 5] - lp.a1 * s[i + 6] - lp.a2 * s[i + 7]
        s[i + 5] = s[i + 4]; s[i + 4] = h
        s[i + 7] = s[i + 6]; s[i + 6] = l
        return l
    }

    /** Normalised (a0 = 1) biquad coefficients, from the RBJ audio EQ cookbook. */
    private class Biquad(
        val b0: Float,
        val b1: Float,
        val b2: Float,
        val a1: Float,
        val a2: Float,
    ) {
        companion object {
            val IDENTITY = Biquad(1f, 0f, 0f, 0f, 0f)

            fun highPass(f0: Double, sampleRate: Int): Biquad {
                if (sampleRate <= 0 || f0 <= 0.0 || f0 >= sampleRate * 0.49) return IDENTITY
                val w0 = 2 * PI * f0 / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2 * Q)
                val a0 = 1 + alpha
                return Biquad(
                    b0 = ((1 + cosW0) / 2 / a0).toFloat(),
                    b1 = (-(1 + cosW0) / a0).toFloat(),
                    b2 = ((1 + cosW0) / 2 / a0).toFloat(),
                    a1 = (-2 * cosW0 / a0).toFloat(),
                    a2 = ((1 - alpha) / a0).toFloat(),
                )
            }

            fun lowPass(f0: Double, sampleRate: Int): Biquad {
                if (sampleRate <= 0 || f0 <= 0.0 || f0 >= sampleRate * 0.49) return IDENTITY
                val w0 = 2 * PI * f0 / sampleRate
                val cosW0 = cos(w0)
                val alpha = sin(w0) / (2 * Q)
                val a0 = 1 + alpha
                return Biquad(
                    b0 = ((1 - cosW0) / 2 / a0).toFloat(),
                    b1 = ((1 - cosW0) / a0).toFloat(),
                    b2 = ((1 - cosW0) / 2 / a0).toFloat(),
                    a1 = (-2 * cosW0 / a0).toFloat(),
                    a2 = ((1 - alpha) / a0).toFloat(),
                )
            }
        }
    }

    companion object {
        /** Share of the band-passed path in the mix; the dry path gets the rest. */
        private const val MIX = 0.45f
        private const val HIGH_PASS_HZ = 250.0
        private const val LOW_PASS_HZ = 3800.0

        /** Butterworth: the flattest passband a second-order section has. */
        private val Q = 1.0 / sqrt(2.0)

        /** −18 dBFS. */
        private const val THRESHOLD = 0.12589254f
        private const val RATIO = 3f
        private const val ATTACK_S = 0.010
        private const val RELEASE_S = 0.250

        private fun readShortLe(buffer: ByteBuffer, pos: Int): Short =
            ((buffer.get(pos).toInt() and 0xFF) or (buffer.get(pos + 1).toInt() shl 8)).toShort()

        private fun readIntLe(buffer: ByteBuffer, pos: Int): Int =
            (buffer.get(pos).toInt() and 0xFF) or
                ((buffer.get(pos + 1).toInt() and 0xFF) shl 8) or
                ((buffer.get(pos + 2).toInt() and 0xFF) shl 16) or
                (buffer.get(pos + 3).toInt() shl 24)
    }
}
