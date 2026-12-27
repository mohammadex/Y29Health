package com.example.y29health

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class Settings(
    val syncMin: Int = 15,
    val monitorOn: Boolean = true,
    val monitorMin: Int = 30,
    val weatherOn: Boolean = true,
    val weatherMin: Int = 60,
    val addressOn: Boolean = true,
    val monDays: Int = 127,
    val monFrom: Int = 0,
    val monTo: Int = 24,
    val locMin: Int = 0,
    val wxOff: Int = 21,
    val msgBudget: Int = 36,
    val smartQueue: Boolean = true,
    val findPhoneOn: Boolean = true,
    val musicOn: Boolean = true,
    val alertsOn: Boolean = true,
    val antiLost: Boolean = false,
    val noticeOn: Boolean = false,
    val noticeApps: String = "org.telegram.messenger,com.whatsapp,ir.nasim,ir.eitaa.messenger,com.google.android.apps.messaging,com.samsung.android.messaging,com.instagram.android,com.google.android.gm",
    val callOn: Boolean = true,
    val stepGoal: Int = 8000,
    val shiftHours: Double = 0.0,
    val autoStart: Boolean = true,
    val lang: Int = 0,
    val lat: Double? = null,
    val lon: Double? = null,
    val mac: String? = null,
)

object Prefs {
    lateinit var raw: SharedPreferences
        private set
    val flow = MutableStateFlow(Settings())
    private var inited = false

    fun init(ctx: Context) {
        if (inited) return
        raw = ctx.applicationContext.getSharedPreferences("y29", Context.MODE_PRIVATE)
        flow.value = Settings(
            syncMin = raw.getInt("syncMin", 15),
            monitorOn = raw.getBoolean("monitorOn", true),
            monitorMin = raw.getInt("monitorMin", 30),
            weatherOn = raw.getBoolean("weatherOn3", true),
            weatherMin = raw.getInt("weatherMin", 60),
            addressOn = raw.getBoolean("addressOn", true),
            monDays = raw.getInt("monDays", 127), monFrom = raw.getInt("monFrom", 0), monTo = raw.getInt("monTo", 24), locMin = raw.getInt("locMin", 0), wxOff = raw.getInt("wxOff", 21), msgBudget = raw.getInt("msgBudget", 36), smartQueue = raw.getBoolean("smartQueue", true), findPhoneOn = raw.getBoolean("findPhoneOn", true), musicOn = raw.getBoolean("musicOn", true), alertsOn = raw.getBoolean("alertsOn", true), antiLost = raw.getBoolean("antiLost", false), noticeOn = raw.getBoolean("noticeOn", false), noticeApps = raw.getString("noticeApps", "org.telegram.messenger,com.whatsapp,ir.nasim,ir.eitaa.messenger,com.google.android.apps.messaging,com.samsung.android.messaging,com.instagram.android,com.google.android.gm") ?: "", callOn = raw.getBoolean("callOn", true),
            stepGoal = raw.getInt("stepGoal", 8000),
            shiftHours = raw.getString("shift", "0")?.toDoubleOrNull() ?: 0.0,
            autoStart = raw.getBoolean("autoStart", true),
            lang = raw.getInt("lang", 0),
            lat = raw.getString("lat", null)?.toDoubleOrNull(),
            lon = raw.getString("lon", null)?.toDoubleOrNull(),
            mac = raw.getString("mac", null),
        )
        inited = true
    }

    val s: Settings get() = flow.value

    fun update(f: (Settings) -> Settings) {
        val n = f(flow.value)
        flow.value = n
        raw.edit()
            .putInt("syncMin", n.syncMin).putBoolean("monitorOn", n.monitorOn).putInt("monitorMin", n.monitorMin)
            .putBoolean("weatherOn3", n.weatherOn).putInt("weatherMin", n.weatherMin).putBoolean("addressOn", n.addressOn)
            .putInt("monDays", n.monDays).putInt("monFrom", n.monFrom).putInt("monTo", n.monTo).putInt("locMin", n.locMin).putInt("wxOff", n.wxOff).putInt("msgBudget", n.msgBudget).putBoolean("smartQueue", n.smartQueue).putBoolean("findPhoneOn", n.findPhoneOn).putBoolean("musicOn", n.musicOn).putBoolean("alertsOn", n.alertsOn).putBoolean("antiLost", n.antiLost).putBoolean("noticeOn", n.noticeOn).putString("noticeApps", n.noticeApps).putBoolean("callOn", n.callOn)
            .putInt("stepGoal", n.stepGoal).putString("shift", n.shiftHours.toString()).putBoolean("autoStart", n.autoStart).putInt("lang", n.lang)
            .putString("lat", n.lat?.toString()).putString("lon", n.lon?.toString()).putString("mac", n.mac)
            .apply()
    }
}

data class UiState(
    val msgUsed: Int = 0,
    val sleepMin: Int = 0,
    val sleepDeep: Int = 0,
    val sleepLight: Int = 0,
    val status: String = "متوقف",
    val connected: Boolean = false,
    val running: Boolean = false,
    val battery: Int = -1,
    val steps: Long = 0,
    val kcal: Long = 0,
    val dist: Long = 0,
    val hr: Int = 0,
    val hrTime: Long = 0,
    val spo2: Int = 0,
    val spo2Time: Long = 0,
    val lastSync: Long = 0,
    val lastHc: String = "",
    val weather: String = "",
    val address: String = "",
    val measuring: String = "",
    val dialInfo: String = "",
    val dialIds: String = "",
    val dialProgress: Float = 0f,
    val dialStatus: String = "",
    val log: List<String> = emptyList(),
)

object AppBus {
    val state = MutableStateFlow(UiState())
    fun update(f: (UiState) -> UiState) = state.update(f)
    fun log(s: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        state.update { it.copy(log = (it.log + "$t $s").takeLast(300)) }
    }
}

/** Wall-clock slots (minute of hour). Weather is kept >= 3 min away from sync / measurement / location slots. */
object Slots {
    const val MEAS_OFF = 7
    const val LOC_OFF = 11
    fun mins(period: Int, off: Int): List<Int> =
        if (period <= 0) emptyList() else if (period >= 60) listOf(off % 60) else (0 until 60 / period).map { (off + it * period) % 60 }
    fun others(s: Settings): List<Int> =
        mins(s.syncMin, 0) + (if (s.monitorOn) mins(s.monitorMin, MEAS_OFF) else emptyList()) + mins(s.locMin, LOC_OFF)
    fun far(m: Int, o: List<Int>): Boolean = o.all { val d = Math.abs(m - it) % 60; minOf(d, 60 - d) >= 3 }
    fun wxOk(s: Settings, off: Int): Boolean = mins(s.weatherMin, off).all { far(it, others(s)) }
    fun wxEff(s: Settings): Int = if (wxOk(s, s.wxOff)) s.wxOff else (0 until 60).firstOrNull { wxOk(s, it) } ?: s.wxOff
}
