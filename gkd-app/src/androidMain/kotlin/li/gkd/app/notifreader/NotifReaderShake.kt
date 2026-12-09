package li.gkd.app.notifreader

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 摇晃静音。模型照 VoiceNotify Shake.kt：加速度计，jerk = |Δ合加速度| × 10。
 * 阈值 15（CHANGE_LIST C6 的数字；单位是 VoiceNotify 的 jerk 单位，约等于合加速度变化 1.5 m/s²，
 * 真机手感以 G3 实测为准）；触发后静音 30 秒，1 秒内防抖。
 * 只在朗读时启用（service 在队列非空时 enable，读完 disable），平时不监听，省电。
 * 落盘位置：gkd-app/src/androidMain/kotlin/li/gkd/app/notifreader/NotifReaderShake.kt
 */
class NotifReaderShake(context: Context) : SensorEventListener {
    companion object {
        private const val TAG = "NotifReaderShake"
        const val JERK_THRESHOLD = 15f
        const val MUTE_DURATION_MS = 30_000L
        const val DEBOUNCE_MS = 1_000L
    }

    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    var onShake: (() -> Unit)? = null
    private var isListening = false
    private var accelCurrent = 0f
    private var accelLast = 0f
    private var lastTriggerMs = 0L

    fun enable() {
        if (isListening || sensor == null) return
        isListening = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        Log.d(TAG, "Shake listener enabled=$isListening")
    }

    fun disable() {
        if (!isListening) return
        manager.unregisterListener(this)
        isListening = false
        accelCurrent = 0f
        accelLast = 0f
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        accelCurrent = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        val jerk = if (accelLast != 0f) abs(accelCurrent - accelLast) * 10 else 0f
        val now = System.currentTimeMillis()
        if (jerk >= JERK_THRESHOLD && now - lastTriggerMs >= DEBOUNCE_MS) {
            lastTriggerMs = now
            onShake?.invoke()
        }
        accelLast = accelCurrent
    }
}
