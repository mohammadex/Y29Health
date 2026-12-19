package com.example.y29health

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.Instant
import java.time.ZoneId

data class WState(val type: Int, val startMs: Long, val distM: Double = 0.0)

/** Phone-side workout sessions (walking / home workout / skating) saved to Health Connect. GPS distance for walking and skating. */
object Workout {
    class T(val label: String, val hc: Int, val gps: Boolean)
    val TYPES = listOf(
        T("🚶 پیاده‌روی", ExerciseSessionRecord.EXERCISE_TYPE_WALKING, true),
        T("🏠 ورزش در خانه", ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS, false),
        T("🛼 اسکیت", ExerciseSessionRecord.EXERCISE_TYPE_SKATING, true),
    )
    val state = MutableStateFlow<WState?>(null)
    val active: Boolean get() = state.value != null
    private var last: Location? = null
    private var lm: LocationManager? = null
    private val ls = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            val s = state.value ?: return
            if (l.hasAccuracy() && l.accuracy > 35f) return
            val p = last; last = l
            if (p != null) state.value = s.copy(distM = s.distM + p.distanceTo(l))
        }
    }

    @SuppressLint("MissingPermission")
    fun start(ctx: Context, type: Int) {
        last = null; state.value = WState(type, System.currentTimeMillis())
        if (TYPES[type].gps) Altimeter.start(ctx)
        AppBus.log("ورزش شروع شد: ${TYPES[type].label}")
        if (TYPES[type].gps) try {
            lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 3000L, 3f, ls, Looper.getMainLooper())
        } catch (e: Exception) { AppBus.log("GPS ورزش: $e") }
    }

    suspend fun stop(ctx: Context): String {
        try { lm?.removeUpdates(ls) } catch (_: Exception) {}
        Altimeter.stop()
        val s = state.value ?: return "ورزشی در جریان نیست"
        state.value = null
        val st = Instant.ofEpochMilli(s.startMs); val en = Instant.now()
        if (en.epochSecond - st.epochSecond < 60) return "ورزش کمتر از یک دقیقه بود؛ ذخیره نشد"
        val w = HealthWriter(ctx)
        if (!w.available() || !w.hasPermissions()) return "مجوز Health Connect را (برای ورزش) دوباره بده"
        val so = ZoneId.systemDefault().rules.getOffset(st); val eo = ZoneId.systemDefault().rules.getOffset(en)
        val recs = mutableListOf<androidx.health.connect.client.records.Record>(
            ExerciseSessionRecord(startTime = st, startZoneOffset = so, endTime = en, endZoneOffset = eo, metadata = Metadata(), exerciseType = TYPES[s.type].hc, title = TYPES[s.type].label.drop(2)))
        if (s.distM >= 50) recs.add(DistanceRecord(startTime = st, startZoneOffset = so, endTime = en, endZoneOffset = eo, distance = Length.meters(s.distM), metadata = Metadata()))
        return try { w.insert(recs); AppBus.log("ورزش ذخیره شد: ${s.distM.toInt()} m"); "ورزش در Health Connect ذخیره شد" } catch (e: Exception) { AppBus.log("ذخیره‌ی ورزش: $e"); "خطا در ذخیره: ${e.message}" }
    }
}
