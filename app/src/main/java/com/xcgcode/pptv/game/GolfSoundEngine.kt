package com.xcgcode.pptv.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 零外部音频资源依赖的 44.1kHz PCM 合成音效器：
 * 为挥杆击球、撞墙、球撞球、落水、传送门和进洞欢呼提供清脆立体的客厅电视音效。
 */
class GolfSoundEngine(private val scope: CoroutineScope) {

    private val sampleRate = 22050
    private val swingClip = synthStrike(baseFreq = 260.0, durationSec = 0.11, noiseMix = 0.55)
    private val wallClip = synthStrike(baseFreq = 420.0, durationSec = 0.07, noiseMix = 0.25)
    private val bumpClip = synthToneSweep(startFreq = 320.0, endFreq = 690.0, durationSec = 0.12)
    private val waterClip = synthToneSweep(startFreq = 520.0, endFreq = 160.0, durationSec = 0.22)
    private val portalClip = synthToneSweep(startFreq = 360.0, endFreq = 1180.0, durationSec = 0.24)
    private val sinkClip = synthChordArpeggio(listOf(523.25, 659.25, 783.99, 1046.50), noteDurSec = 0.085)

    fun playSwing(power: Float) = playPcm(swingClip, volume = (0.45f + power * 0.55f).coerceIn(0.3f, 1f))
    fun playWall() = playPcm(wallClip, volume = 0.55f)
    fun playBump() = playPcm(bumpClip, volume = 0.85f)
    fun playWater() = playPcm(waterClip, volume = 0.75f)
    fun playPortal() = playPcm(portalClip, volume = 0.80f)
    fun playSink() = playPcm(sinkClip, volume = 0.95f)

    private fun playPcm(samples: ShortArray, volume: Float) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(2048)
                val padded = if (samples.size * 2 < minBuf) {
                    samples.copyOf((minBuf + 1) / 2)
                } else {
                    samples
                }
                val byteCount = padded.size * 2
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val track = AudioTrack(
                    attrs,
                    fmt,
                    byteCount,
                    AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                )
                track.write(padded, 0, padded.size)
                track.setVolume(volume)
                track.play()
                val waitMs = ((padded.size.toDouble() / sampleRate) * 1000.0).toLong() + 80L
                Thread.sleep(waitMs)
                track.stop()
                track.release()
            }
        }
    }

    private fun synthStrike(baseFreq: Double, durationSec: Double, noiseMix: Double): ShortArray {
        val n = (sampleRate * durationSec).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            val env = exp(-t * 36.0)
            val tone = sin(2.0 * PI * baseFreq * t * (1.0 - t * 2.0))
            val noise = (Random.nextDouble() * 2.0 - 1.0) * exp(-t * 60.0)
            val v = (tone * (1.0 - noiseMix) + noise * noiseMix) * env
            out[i] = (v * 26000.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun synthToneSweep(startFreq: Double, endFreq: Double, durationSec: Double): ShortArray {
        val n = (sampleRate * durationSec).toInt()
        val out = ShortArray(n)
        var phase = 0.0
        for (i in 0 until n) {
            val p = i.toDouble() / n
            val freq = startFreq + (endFreq - startFreq) * p
            phase += 2.0 * PI * freq / sampleRate
            val env = sin(PI * p) * exp(-p * 2.2)
            out[i] = (sin(phase) * env * 24000.0).toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun synthChordArpeggio(freqs: List<Double>, noteDurSec: Double): ShortArray {
        val perNote = (sampleRate * noteDurSec).toInt()
        val tail = (sampleRate * 0.25).toInt()
        val total = perNote * freqs.size + tail
        val out = ShortArray(total)
        freqs.forEachIndexed { idx, f ->
            val start = idx * perNote
            val len = perNote + tail
            for (i in 0 until len) {
                val pos = start + i
                if (pos >= total) break
                val t = i.toDouble() / sampleRate
                val env = exp(-t * 8.5)
                val v = sin(2.0 * PI * f * t) * 0.7 + sin(4.0 * PI * f * t) * 0.2
                val sum = out[pos] + (v * env * 14000.0).toInt()
                out[pos] = sum.coerceIn(-32767, 32767).toShort()
            }
        }
        return out
    }
}
