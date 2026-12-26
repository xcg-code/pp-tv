package com.xcgcode.pptv.richman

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
 * 零外部资源依赖的大富翁桌游合成音效引擎：
 * 掷骰子清脆滚动、棋子跳跃哒哒声、买房叮咚、盖楼欢呼、惨痛交租警报、阴间道具释放、首富颁奖礼花！
 */
class RichmanSoundEngine(private val scope: CoroutineScope) {
    private val sampleRate = 22050

    fun playDiceRoll() = playChime(listOf(420f to 45, 560f to 45, 480f to 45, 640f to 55, 780f to 70), 0.25f)
    fun playHop() = playTone(480f, 720f, 55, 0.20f)
    fun playBuyOrBuild() = playChime(listOf(523f to 75, 659f to 75, 784f to 90, 1046f to 160), 0.30f)
    fun playCashGain() = playChime(listOf(880f to 65, 1175f to 130), 0.28f)
    fun playPayRent() = playChime(listOf(520f to 95, 390f to 95, 280f to 180), 0.30f)
    fun playCardCast() = playTone(320f, 980f, 200, 0.28f)
    fun playBomb() = playNoiseBurst(240, 0.32f)
    fun playWinFanfare() = playChime(listOf(523f to 90, 659f to 90, 784f to 90, 1046f to 140, 1318f to 260), 0.34f)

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
                val raw = (Random.nextFloat() * 2f - 1f) * 0.65f + sin(2.0 * PI * 90.0 * i / sampleRate).toFloat() * 0.35f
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
