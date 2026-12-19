package com.example.y29health

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow

/** Phone barometer altitude; during a workout it is also sent to the watch (B5, every 15 s, max 120 like the vendor app). */
object Altimeter : SensorEventListener {
    val alt = MutableStateFlow<Float?>(null)
    private var sm: SensorManager? = null
    private var lastSend = 0L
    private var sent = 0

    fun start(ctx: Context) {
        sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val s = sm?.getDefaultSensor(Sensor.TYPE_PRESSURE)
        if (s == null) { AppBus.log("فشارسنج گوشی موجود نیست"); return }
        sent = 0; lastSend = 0
        sm?.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL)
    }
    fun stop() { try { sm?.unregisterListener(this) } catch (_: Exception) {}; alt.value = null }

    override fun onSensorChanged(e: SensorEvent) {
        val hpa = e.values[0]
        val a = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hpa)
        alt.value = a
        val now = System.currentTimeMillis()
        if (now - lastSend >= 15_000 && sent < 120) { lastSend = now; sent++; SyncService.instance?.sendAltitude(a.toInt(), (hpa * 100).toInt()) }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
