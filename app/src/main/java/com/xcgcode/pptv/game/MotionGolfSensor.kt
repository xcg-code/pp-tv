package com.xcgcode.pptv.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 100Hz 原生硬件体感高尔夫球杆引擎：
 * - 瞄准：优先使用 TYPE_GAME_ROTATION_VECTOR（无磁力计干扰、任意握持倾角均不漂移）实时映射水平指向到电视瞄准线；
 *   若设备无旋转矢量传感器，自动降级为陀螺仪偏航积分。
 * - 挥杆：按住全屏握杆区立刻锁定当前瞄准角，实时融合 3D 陀螺仪角速度 + 线性加速度检测完整挥杆峰值，
 *   轻挥出精准推杆、猛挥出火焰暴击，并带真实震动触觉反馈。
 */
class MotionGolfSensor(
    private val context: Context,
    private val onAimChanged: (angleRad: Float, charging: Boolean, power: Float) -> Unit,
    private val onSwingFired: (angleRad: Float, power: Float, spin: Float) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private var hasGameRotVector = false
    private var hasLinearAccel = false
    private var hasZeroAzimuth = false
    private var zeroAzimuthRad = 0f
    private var rawAzimuthRad = 0f
    private var currentAimRad = 0f
    private var lockedAimRad = 0f

    // 陀螺仪降级积分用
    private var lastGyroTsNs = 0L

    // 高通滤波重力估算（仅在无硬件 LINEAR_ACCELERATION 时启用）
    private val gravityEst = FloatArray(3)
    private var gravityInited = false

    // 个人灵敏度参数（每台手机独立调节并本机保存，实时生效）
    @Volatile
    var swingSensitivity: Float = 1.0f // 0.6f(稳重大挥) .. 1.6f(轻松省力)

    @Volatile
    var aimSensitivity: Float = 1.5f   // 0.8f(精细微调) .. 2.2f(轻转全屏)

    // 挥杆实时状态
    @Volatile
    private var gripHeld = false
    private var latestGyroMag = 0f
    private var latestGyroY = 0f
    private var latestLinAccelMag = 0f
    private var peakMotionScore = 0f
    private var peakTimestampMs = 0L
    private var peakWristSpin = 0f
    private var firedThisHold = false
    private var lastSwingFiredMs = 0L
    private var lastTickBucket = 0
    private var lastAimEmitMs = 0L

    val hasHardwareMotionSensors: Boolean
        get() {
            val sm = sensorManager ?: return false
            return sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null ||
                sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null ||
                sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
        }

    fun start() {
        val sm = sensorManager ?: return
        stop()
        hasZeroAzimuth = false
        lastGyroTsNs = 0L
        gravityInited = false

        val rotSensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        hasGameRotVector = rotSensor != null
        rotSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }

        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        val linSensor = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        hasLinearAccel = linSensor != null
        if (linSensor != null) {
            sm.registerListener(this, linSensor, SensorManager.SENSOR_DELAY_GAME)
        } else {
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        gripHeld = false
    }

    /**
     * 将当前手机指向归零为电视正右方（0 弧度）或指定基准角，方便玩家随时摆正握姿。
     */
    fun recenterTo(targetAngleRad: Float = 0f) {
        zeroAzimuthRad = rawAzimuthRad
        hasZeroAzimuth = true
        currentAimRad = targetAngleRad
        lockedAimRad = targetAngleRad
        vibratePulse(18L, 120)
        onAimChanged(currentAimRad, gripHeld && !firedThisHold, 0f)
    }

    /**
     * 允许在手机上微调角度（兜底兼容无陀螺仪的老手机）。
     */
    fun nudgeAim(deltaRad: Float) {
        currentAimRad = wrapAngle(currentAimRad + deltaRad)
        if (!gripHeld) {
            onAimChanged(currentAimRad, false, 0f)
        }
    }

    /**
     * 全屏盲按握杆键：按下立刻锁定当前方向进入挥杆待命态，松手取消蓄力。
     */
    fun setGripHeld(held: Boolean) {
        if (held == gripHeld) return
        gripHeld = held
        if (held) {
            lockedAimRad = currentAimRad
            peakMotionScore = 0f
            peakTimestampMs = 0L
            peakWristSpin = 0f
            firedThisHold = false
            lastTickBucket = 0
            vibratePulse(20L, 150)
            onAimChanged(lockedAimRad, true, 0.08f)
        } else {
            peakMotionScore = 0f
            lastTickBucket = 0
            onAimChanged(currentAimRad, false, 0f)
        }
    }

    fun triggerHapticByKind(kind: String) {
        when (kind) {
            "MY_TURN" -> vibratePattern(longArrayOf(0, 35, 55, 65))
            "SINK" -> vibratePattern(longArrayOf(0, 45, 55, 95))
            "BUMP" -> vibratePulse(52L, 240)
            "WATER" -> vibratePattern(longArrayOf(0, 30, 35, 30))
            "PORTAL" -> vibratePattern(longArrayOf(0, 22, 25, 45))
            "WALL" -> vibratePulse(18L, 130)
            else -> vibratePulse(32L, 180)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orientation)
                val az = orientation[0]
                rawAzimuthRad = az
                if (!hasZeroAzimuth) {
                    zeroAzimuthRad = az
                    hasZeroAzimuth = true
                }
                if (!gripHeld) {
                    // 按个人瞄准灵敏度映射：手腕左右轻转即可丝滑覆盖电视果岭全角度
                    val delta = wrapAngle(az - zeroAzimuthRad)
                    currentAimRad = wrapAngle(delta * aimSensitivity.coerceIn(0.6f, 2.5f))
                    emitAimThrottled(currentAimRad, charging = false, power = 0f)
                }
            }

            Sensor.TYPE_GYROSCOPE -> {
                val gx = event.values[0]
                val gy = event.values[1]
                val gz = event.values[2]
                latestGyroMag = sqrt(gx * gx + gy * gy + gz * gz)
                latestGyroY = gy

                if (!hasGameRotVector && lastGyroTsNs != 0L && !gripHeld) {
                    val dt = (event.timestamp - lastGyroTsNs) / 1_000_000_000f
                    if (dt in 0.001f..0.1f) {
                        currentAimRad = wrapAngle(currentAimRad - gz * dt * aimSensitivity.coerceIn(0.6f, 2.5f))
                        emitAimThrottled(currentAimRad, charging = false, power = 0f)
                    }
                }
                lastGyroTsNs = event.timestamp
                evaluateSwingSample()
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]
                latestLinAccelMag = sqrt(ax * ax + ay * ay + az * az)
                evaluateSwingSample()
            }

            Sensor.TYPE_ACCELEROMETER -> {
                if (!hasLinearAccel) {
                    if (!gravityInited) {
                        gravityEst[0] = event.values[0]
                        gravityEst[1] = event.values[1]
                        gravityEst[2] = event.values[2]
                        gravityInited = true
                    }
                    val alpha = 0.82f
                    gravityEst[0] = alpha * gravityEst[0] + (1f - alpha) * event.values[0]
                    gravityEst[1] = alpha * gravityEst[1] + (1f - alpha) * event.values[1]
                    gravityEst[2] = alpha * gravityEst[2] + (1f - alpha) * event.values[2]
                    val lx = event.values[0] - gravityEst[0]
                    val ly = event.values[1] - gravityEst[1]
                    val lz = event.values[2] - gravityEst[2]
                    latestLinAccelMag = sqrt(lx * lx + ly * ly + lz * lz)
                    evaluateSwingSample()
                }
            }
        }
    }

    private fun evaluateSwingSample() {
        if (!gripHeld || firedThisHold) return
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastSwingFiredMs < 650L) return

        // 综合 3D 挥杆角速度与线性加速度，再乘以个人挥杆灵敏度倍率
        val rawMotion = (latestGyroMag / 10.0f) * 0.65f + (latestLinAccelMag / 22.0f) * 0.35f
        val motionScore = rawMotion * swingSensitivity.coerceIn(0.55f, 1.8f)

        if (motionScore > peakMotionScore) {
            peakMotionScore = motionScore
            peakTimestampMs = nowMs
            peakWristSpin = latestGyroY
        }

        val livePower = ((peakMotionScore - 0.10f) / 0.92f).coerceIn(0.08f, 1.0f)
        if (peakMotionScore > 0.16f) {
            val bucket = when {
                livePower >= 0.85f -> 3
                livePower >= 0.55f -> 2
                livePower >= 0.28f -> 1
                else -> 0
            }
            if (bucket > lastTickBucket) {
                lastTickBucket = bucket
                vibratePulse(14L, 110 + bucket * 35)
            }
            emitAimThrottled(lockedAimRad, charging = true, power = livePower)
        }

        // 峰值回落判定：挥杆越过最低点瞬间击出，手感和响应零迟滞
        val reachedThreshold = peakMotionScore >= 0.24f
        val passedPeak = peakTimestampMs > 0L && (
            motionScore < peakMotionScore * 0.68f || (nowMs - peakTimestampMs >= 115L)
        )
        if (reachedThreshold && passedPeak) {
            val finalPower = ((peakMotionScore - 0.12f) / 0.92f).coerceIn(0.18f, 1.0f)
            val spin = if (abs(peakWristSpin) > 2.2f) {
                (peakWristSpin / 20f).coerceIn(-0.32f, 0.32f)
            } else {
                0f
            }
            firedThisHold = true
            lastSwingFiredMs = nowMs
            peakMotionScore = 0f
            vibratePulse((42L + (finalPower * 38f).toLong()), (180 + (finalPower * 75f).toInt()).coerceAtMost(255))
            onSwingFired(lockedAimRad, finalPower, spin)
        }
    }

    private fun emitAimThrottled(angle: Float, charging: Boolean, power: Float) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAimEmitMs >= 32L) {
            lastAimEmitMs = now
            onAimChanged(angle, charging, power)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun wrapAngle(rad: Float): Float {
        var a = rad
        val twoPi = (2.0 * PI).toFloat()
        while (a > PI) a -= twoPi
        while (a < -PI) a += twoPi
        return a
    }

    private fun vibratePulse(durationMs: Long, amplitude: Int) {
        runCatching {
            val vib = getVibrator() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255)))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(durationMs)
            }
        }
    }

    private fun vibratePattern(timings: LongArray) {
        runCatching {
            val vib = getVibrator() ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(timings, -1))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(timings, -1)
            }
        }
    }

    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}
