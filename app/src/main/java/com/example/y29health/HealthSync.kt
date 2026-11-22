package com.example.y29health

import android.content.Context
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class Daily(val steps: Long, val kcal: Long, val dist: Long)
data class Meas(val ts: Long, val hr: Int, val sbp: Int, val dbp: Int, val spo2: Int)
data class SleepRec(val ts: Long, val dur: Int, val type: Int)

class HealthSync(ctx: Context) {
    val hc = HealthWriter(ctx)
    val daily = LinkedHashMap<LocalDate, Daily>()
    val meas = LinkedHashMap<Long, Meas>()
    val sleeps = ArrayList<SleepRec>()
    private val mutex = Mutex()

    /** Returns number of records written, 0 if nothing new, -1 on failure/no permission. */
    suspend fun flush(log: (String) -> Unit): Int = mutex.withLock {
        try {
            if (!hc.available()) { log("Health Connect در دسترس نیست"); return@withLock -1 }
            if (!hc.hasPermissions()) { log("مجوز Health Connect داده نشده"); return@withLock -1 }
            val raw = Prefs.raw
            val zone = ZoneId.systemDefault()
            val now = Instant.now()
            val shift = (Prefs.s.shiftHours * 3600).toLong()
            val recs = ArrayList<Record>()
            val commits = ArrayList<Pair<String, String>>()
            val dailySnap = daily.toMap()
            val measSnap = meas.toMap()
            val sleepSnap = sleeps.toList()

            for ((date, t) in dailySnap) {
                val key = "v2_$date"
                val prev = raw.getString(key, null)?.split(",")
                var pS = prev?.getOrNull(0)?.toLongOrNull() ?: 0L
                var pK = prev?.getOrNull(1)?.toLongOrNull() ?: 0L
                var pD = prev?.getOrNull(2)?.toLongOrNull() ?: 0L
                if (t.steps < pS) { pS = 0; pK = 0; pD = 0 } // watch counter was reset (e.g. watch reboot)
                val dayStart = date.atStartOfDay(zone).toInstant()
                val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1)
                val start = prev?.getOrNull(3)?.toLongOrNull()?.let { Instant.ofEpochMilli(it) } ?: dayStart
                var end = if (now.isBefore(dayEnd)) now else dayEnd
                if (!end.isAfter(start)) { if (start.isBefore(dayEnd)) end = start.plusSeconds(1) else continue }
                val so = zone.rules.getOffset(start)
                val eo = zone.rules.getOffset(end)
                val dS = t.steps - pS
                if (dS <= 0) continue
                recs.add(StepsRecord(count = dS, startTime = start, startZoneOffset = so, endTime = end, endZoneOffset = eo, metadata = Metadata()))
                val dD = t.dist - pD
                if (dD > 0) recs.add(DistanceRecord(startTime = start, startZoneOffset = so, endTime = end, endZoneOffset = eo, distance = Length.meters(dD.toDouble()), metadata = Metadata()))
                val dK = t.kcal - pK
                if (dK > 0) recs.add(ActiveCaloriesBurnedRecord(startTime = start, startZoneOffset = so, endTime = end, endZoneOffset = eo, energy = Energy.kilocalories(dK.toDouble()), metadata = Metadata()))
                commits.add(key to "${t.steps},${t.kcal},${t.dist},${end.toEpochMilli()}")
            }

            for ((ts, m) in measSnap) {
                val time = Instant.ofEpochSecond(ts - shift)
                if (time.isAfter(now.plusSeconds(300))) { log("زمان رکورد در آینده است؛ شیفت زمانی را تنظیم کن"); continue }
                val off = zone.rules.getOffset(time)
                if (m.hr in 30..220) {
                    recs.add(HeartRateRecord(
                        startTime = time, startZoneOffset = off, endTime = time.plusSeconds(1), endZoneOffset = off,
                        samples = listOf(HeartRateRecord.Sample(time, m.hr.toLong())),
                        metadata = Metadata(clientRecordId = "y29-hr-$ts")))
                }
                if (m.spo2 in 70..100) {
                    recs.add(OxygenSaturationRecord(
                        time = time, zoneOffset = off, percentage = Percentage(m.spo2.toDouble()),
                        metadata = Metadata(clientRecordId = "y29-spo2-$ts")))
                }
            }

            // sleep: consecutive stage records (ts, minutes, type) -> one session with stages
            val sorted = sleepSnap.distinctBy { it.ts }.sortedBy { it.ts }
            var cur = ArrayList<SleepRec>()
            val sessions = ArrayList<List<SleepRec>>()
            var lastEnd = -1L
            for (r in sorted) {
                if (cur.isNotEmpty() && r.ts - lastEnd > 30 * 60) { sessions.add(cur); cur = ArrayList() }
                cur.add(r); lastEnd = r.ts + r.dur * 60L
            }
            if (cur.isNotEmpty()) sessions.add(cur)
            for (sess in sessions) {
                val st = Instant.ofEpochSecond(sess.first().ts - shift)
                val lastR = sess.last()
                val en = Instant.ofEpochSecond(lastR.ts + lastR.dur * 60L - shift)
                if (!en.isAfter(st) || en.isAfter(now.plusSeconds(600))) continue
                val stages = sess.map {
                    val a1 = Instant.ofEpochSecond(it.ts - shift)
                    val b1 = Instant.ofEpochSecond(it.ts + maxOf(it.dur, 1) * 60L - shift)
                    val type = when (it.type) {
                        1 -> SleepSessionRecord.STAGE_TYPE_LIGHT   // assumed mapping (unverified)
                        2 -> SleepSessionRecord.STAGE_TYPE_DEEP
                        3 -> SleepSessionRecord.STAGE_TYPE_AWAKE
                        else -> SleepSessionRecord.STAGE_TYPE_SLEEPING
                    }
                    SleepSessionRecord.Stage(a1, b1, type)
                }
                recs.add(SleepSessionRecord(
                    startTime = st, startZoneOffset = zone.rules.getOffset(st),
                    endTime = en, endZoneOffset = zone.rules.getOffset(en),
                    stages = stages,
                    metadata = Metadata(clientRecordId = "y29-sleep-${sess.first().ts}", clientRecordVersion = lastR.ts)))
            }

            if (recs.isEmpty()) return@withLock 0
            hc.insert(recs)
            val e = raw.edit()
            commits.forEach { (k, v) -> e.putString(k, v) }
            e.apply()
            measSnap.keys.forEach { meas.remove(it) }
            sleeps.removeAll(sleepSnap.toSet())
            log("✔ ${recs.size} رکورد در Health Connect نوشته شد")
            recs.size
        } catch (e: Exception) {
            log("خطا در نوشتن Health Connect: $e")
            -1
        }
    }
}
