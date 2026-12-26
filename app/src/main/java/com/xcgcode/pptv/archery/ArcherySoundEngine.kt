package com.xcgcode.pptv.archery

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 零外部资源的射箭合成音效引擎：
 * 拉弓紧绷弦音、心跳压迫感、放箭破空嗖声、中靶木闷响、十环鎏金清鸣、气球/金苹果爆裂、炸弹轰鸣！
 */
class ArcherySoundEngine(private val scope: CoroutineScope) {
    private val sampleRate = 22050

    fun playDrawStart() = playTone(180f, 320f, 130, 0.22f)
    fun playHeartbeat() = playChime(listOf(78f to 65, 62f to 90), 0.30f)
    fun playArrowLoose() = playWhooshAndTwang()
    fun playBullseye() = playChime(listOf(659f to 70, 880f to 80, 1175f to 110, 1568f to 220), 0.34f)
    fun playTargetHit() = playThwack(isMiss = false)
    fun playMiss() = playThwack(isMiss = true)
    fun playPop(golden: Boolean) = if (golden) {
        playChime(listOf(784f to 55, 1046f to 75, 1568f to 180), 0.33f)
    } else {
        playTone(460f, 920f, 80, 0.28f)
    }
    fun playBomb() = playExplosion()
    fun playRoundFanfare() = playChime(listOf(440f to 80, 554f to 80, 659f to 130), 0.28f)
    fun playWinFanfare() = playChime(listOf(523f to 90, 659f to 90, 784f to 90, 1046f to 130, 1318f to 260), 0.35f)

    private fun playWhooshAndTwang() {
        scope.launch(Dispatchers.Default) {
            val count = (sampleRate * 240) / 1000
            val pcm = ShortArray(count)
            var phase = 0.0
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val twangFreq = 260f - 110f * t
                phase += 2.0 * PI * twangFreq / sampleRate
                val twang = sin(phase).toFloat() * exp(-t * 9.0).toFloat() * 0.7f
                val whoosh = (Random.nextFloat() * 2f - 1f) * sin(t * PI).toFloat() * 0.45f
                val sample = (twang + whoosh) * 0.32f
                pcm[i] = (sample * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
            writePcm(pcm)
        }
    }

    private fun playThwack(isMiss: Boolean) {
        scope.launch(Dispatchers.Default) {
            val ms = if (isMiss) 130 else 150
            val count = (sampleRate * ms) / 1000
            val pcm = ShortArray(count)
            var phase = 0.0
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val f = if (isMiss) 115f - 45f * t else 210f - 95f * t
                phase += 2.0 * PI * f / sampleRate
                val env = exp(-t * 11.0).toFloat()
                val raw = sin(phase).toFloat() * 0.72f + (Random.nextFloat() * 2f - 1f) * 0.28f
                pcm[i] = (raw * env * 0.34f * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
            writePcm(pcm)
        }
    }

    private fun playExplosion() {
        scope.launch(Dispatchers.Default) {
            val count = (sampleRate * 320) / 1000
            val pcm = ShortArray(count)
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val env = exp(-t * 4.5).toFloat()
                val raw = (Random.nextFloat() * 2f - 1f) * 0.68f + sin(2.0 * PI * 72.0 * i / sampleRate).toFloat() * 0.32f
                pcm[i] = (raw * env * 0.36f * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
            writePcm(pcm)
        }
    }

    private fun playTone(startHz: Float, endHz: Float, durationMs: Int, gain: Float) {
        scope.launch(Dispatchers.Default) {
            val count = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(count)
            var phase = 0.0
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val freq = startHz + (endHz - startHz) * t
                val env = (1f - t) * (if (t < 0.08f) t / 0.08f else 1f)
                phase += 2.0 * PI * freq / sampleRate
                pcm[i] = (sin(phase) * env * gain * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
            writePcm(pcm)
        }
    }

    private fun playChime(notes: List<Pair<Float, Int>>, gain: Float) {
        scope.launch(Dispatchers.Default) {
            val totalSamples = notes.sumOf { (sampleRate * it.second) / 1000 }
            val pcm = ShortArray(totalSamples)
            var offset = 0
            for ((hz, ms) in notes) {
                val n = (sampleRate * ms) / 1000
                var phase = 0.0
                for (i in 0 until n) {
                    val t = i.toFloat() / n
                    val env = (1f - t * 0.72f) * (if (t < 0.05f) t / 0.05f else 1f)
                    phase += 2.0 * PI * hz / sampleRate
                    val wave = sin(phase) * 0.78 + sin(phase * 2.0) * 0.22
                    pcm[offset + i] = (wave * env * gain * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                }
                offset += n
            }
            writePcm(pcm)
        }
    }

    private fun writePcm(pcm: ShortArray) {
        runCatching {
            val minBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(1024)
            val dataBytes = pcm.size * 2
            val bufBytes = maxOf(dataBytes, minBytes)
            val padded = if (bufBytes > dataBytes) pcm.copyOf(bufBytes / 2) else pcm
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(padded.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(padded, 0, padded.size)
            track.play()
            Thread.sleep((padded.size * 1000L / sampleRate) + 45L)
            track.stop()
            track.release()
        }
    }
}
