package com.xcgcode.pptv.kart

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
 * 零外部音频资源依赖的街机卡丁车合成音效引擎（22050Hz PCM）：
 * 起跑 3-2-1-GO、涡轮氮气、道具箱叮咚、导弹轰炸、香蕉打滑、冲线欢呼。
 */
class KartSoundEngine(private val scope: CoroutineScope) {
    private val sampleRate = 22050

    fun playCountdownBeep(isGo: Boolean) {
        if (isGo) {
            playChime(listOf(880f to 110, 1175f to 220), 0.30f)
        } else {
            playTone(520f, 520f, 130, 0.24f)
        }
    }

    fun playBoost() = playTone(260f, 880f, 220, 0.28f)
    fun playItemPickup() = playChime(listOf(660f to 65, 880f to 65, 1175f to 105), 0.25f)
    fun playMissileLaunch() = playTone(760f, 290f, 180, 0.26f)
    fun playBananaSlip() = playTone(640f, 210f, 200, 0.26f)
    fun playHitExplosion() = playNoiseBurst(230, 0.32f)
    fun playLapChime() = playChime(listOf(587f to 80, 784f to 80, 1046f to 150), 0.28f)
    fun playFinishFanfare() = playChime(listOf(523f to 85, 659f to 85, 784f to 95, 1046f to 240), 0.34f)

    private fun playTone(startHz: Float, endHz: Float, durationMs: Int, gain: Float) {
        scope.launch(Dispatchers.Default) {
            val count = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(count)
            var phase = 0.0
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val freq = startHz + (endHz - startHz) * t
                val env = (1f - t) * (if (t < 0.06f) t / 0.06f else 1f)
                phase += 2.0 * PI * freq / sampleRate
                pcm[i] = (sin(phase) * env * gain * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
            }
            writePcm(pcm)
        }
    }

    private fun playNoiseBurst(durationMs: Int, gain: Float) {
        scope.launch(Dispatchers.Default) {
            val count = (sampleRate * durationMs) / 1000
            val pcm = ShortArray(count)
            for (i in 0 until count) {
                val t = i.toFloat() / count
                val env = exp(-t * 5.0).toFloat()
                val raw = (Random.nextFloat() * 2f - 1f) * 0.65f + sin(2.0 * PI * 95.0 * i / sampleRate).toFloat() * 0.35f
                pcm[i] = (raw * env * gain * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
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
                    val env = (1f - t * 0.75f) * (if (t < 0.05f) t / 0.05f else 1f)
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
