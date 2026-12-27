package com.example.y29health

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.abs

class SyncService : Service() {
    companion object {
        const val CH = "y29_sync"
        const val NID = 1
        const val A_SYNC = "sync"
        const val A_MEASURE = "measure"
        const val A_WEATHER = "weather"
        const val A_RESCHEDULE = "resched"
        const val A_STOP = "stop"
        const val A_STOP_RING = "stopring"

        @Volatile var instance: SyncService? = null

        fun start(ctx: Context, action: String? = null) {
            val i = Intent(ctx, SyncService::class.java)
            if (action != null) i.action = action
            ContextCompat.startForegroundService(ctx, i)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var health: HealthSync
    private lateinit var ble: Y29Ble
    private lateinit var dial: DialManager
    private var started = false
    private var flushPending = false
    private var measuring = false
    private var lastNotif = "در حال راه‌اندازی…"

    private val syncTick = object : Runnable {
        override fun run() { runSync(); main.postDelayed(this, Prefs.s.syncMin * 60_000L) }
    }
    private val monTick = object : Runnable {
        override fun run() {
            if (Prefs.s.monitorOn) measureNow()
            main.postDelayed(this, Prefs.s.monitorMin * 60_000L)
        }
    }
    private val weatherTick = object : Runnable {
        override fun run() {
            if (Prefs.s.weatherOn) pushWeather()
            main.postDelayed(this, Prefs.s.weatherMin * 60_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        instance = this
        try {
            val f = android.content.IntentFilter().apply { addAction("android.intent.action.PHONE_STATE"); addAction(android.content.Intent.ACTION_NEW_OUTGOING_CALL) }
            androidx.core.content.ContextCompat.registerReceiver(this, callRx, f, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { AppBus.log("ثبت گیرنده‌ی تماس: $e") }
        health = HealthSync(this)
        ble = Y29Ble(this, AppBus::log, ::onPacket, ::onState)
        ble.smartProvider = { Prefs.s.smartQueue }
        dial = DialManager(ble, main)
        ble.onWriteDone = { dial.onWriteDone() }
        ble.savedAddress = Prefs.s.mac
        ble.onAddress = { a -> if (Prefs.s.mac != a) Prefs.update { it.copy(mac = a) } }
        ble.onReady = { onReady() }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "همگام‌سازی ساعت", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg(lastNotif)
        when (intent?.action) {
            A_SYNC -> runSync()
            A_MEASURE -> measureNow()
            A_WEATHER -> pushWeather()
            A_RESCHEDULE -> scheduleTicks()
            A_STOP_RING -> Alerts.stopRing(this)
            A_STOP -> { shutdown(); return START_NOT_STICKY }
        }
        if (!started) {
            started = true
            AppBus.update { it.copy(running = true) }
            ble.start()
            scheduleTicks()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val callRx = CallReceiver()
    override fun onDestroy() {
        try { unregisterReceiver(callRx) } catch (_: Exception) {}
        main.removeCallbacksAndMessages(null)
        ble.stop()
        scope.cancel()
        instance = null
        AppBus.update { it.copy(running = false, connected = false, status = "متوقف") }
        super.onDestroy()
    }

    private fun shutdown() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------- notification ----------
    private fun buildNotif(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Y29 Health Bridge")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun startFg(text: String) {
        val n = buildNotif(text)
        if (Build.VERSION.SDK_INT >= 29) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val loc = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (loc) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(NID, n, type)
        } else startForeground(NID, n)
    }

    private var lostRun: Runnable? = null
    private fun lowBattery(pct: Int) {
        val last = Prefs.raw.getLong("lowBatAt", 0L); val now = System.currentTimeMillis()
        if (now - last < 6 * 3600_000L) return
        Prefs.raw.edit().putLong("lowBatAt", now).apply()
        Alerts.notify(this, 43, "باتری ساعت کم است", if (pct >= 0) "$pct٪ باقی مانده" else "ساعت باتری کم اعلام کرد")
    }
    /** Phone asks the watch to vibrate / ring (51 01 start, 51 00 stop; watch answers D1 <state>). Untested. */
    fun sendAntiLost(on: Boolean) { if (ble.ready) ble.sendJob(listOf(byteArrayOf(0x70, if (on) 1 else 0)), Y29Ble.P_REPLY, 0) }
    fun sendMusicInfo(artist: String, title: String) {
        if (!ble.ready || dial.busy || !Prefs.s.musicOn) return
        val fr = (if (artist.isNotBlank()) Protocol.musicFrames(artist, 1) else emptyList()) + Protocol.musicFrames(title, 2)
        ble.sendJob(fr, Y29Ble.P_NORMAL, Y29Ble.K_MUSIC, after = 1_500, replace = true)
        AppBus.log("آهنگ به ساعت: $artist — $title")
    }
    fun findWatch(on: Boolean) {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست"); return }
        ble.sendJob(listOf(byteArrayOf(0x51, if (on) 1 else 0)), Y29Ble.P_REPLY, Y29Ble.K_TIME + 10, replace = true)
    }
    private fun onState(text: String, connected: Boolean) {
        lastNotif = text
        if (!connected) dial.abort("اتصال قطع شد")
        AppBus.update { it.copy(status = text, connected = connected) }
        lostRun?.let { main.removeCallbacks(it) }; lostRun = null
        if (connected) Alerts.cancel(this, 42)
        else if (Prefs.s.alertsOn) { lostRun = Runnable { Alerts.notify(this, 42, "ارتباط با ساعت قطع است", "ساعت دو دقیقه است به گوشی وصل نیست؛ شاید جا مانده یا دور شده") }.also { main.postDelayed(it, 120_000) } }
        getSystemService(NotificationManager::class.java).notify(NID, buildNotif(text))
    }

    // ---------- scheduling ----------
    // One scheduler, one job at a time, >= 60 s of silence between jobs (watch resets when commands overlap).
    private var busyUntil = 0L
    private val lastRun = LongArray(4) // 0 sync, 1 measure, 2 weather, 3 location
    private val sched = object : Runnable {
        override fun run() { try { schedTick() } catch (e: Exception) { AppBus.log("زمان‌بند: $e") }; main.postDelayed(this, 30_000) }
    }
    private fun inWindow(): Boolean {
        val c = java.util.Calendar.getInstance(); val s = Prefs.s
        val dow = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 // Mon=0 .. Sun=6
        if ((s.monDays shr dow) and 1 == 0) return false
        val h = c.get(java.util.Calendar.HOUR_OF_DAY)
        return if (s.monFrom <= s.monTo) h >= s.monFrom && h < s.monTo else h >= s.monFrom || h < s.monTo
    }
    private var readyAt = 0L
    private var wxPending = false
    private fun slot(period: Int, off: Int): Boolean {
        if (period <= 0) return false
        val c = java.util.Calendar.getInstance()
        return Math.floorMod(c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE) - off, period) == 0
    }
    private fun schedTick() {
        if (!ble.ready || dial.busy || phase != 0) return
        val now = System.currentTimeMillis(); if (now < busyUntil) return
        val s = Prefs.s
        fun gate(i: Int) = now - lastRun[i] > 90_000
        val curMin = java.util.Calendar.getInstance().get(java.util.Calendar.MINUTE)
        when {
            slot(s.syncMin, 0) && gate(0) -> { lastRun[0] = now; busyUntil = now + 60_000; runSync() }
            s.monitorOn && !Workout.active && slot(s.monitorMin, Slots.MEAS_OFF) && gate(1) -> { lastRun[1] = now; if (inWindow()) { busyUntil = now + 180_000; measureNow() } }
            s.weatherOn && slot(s.weatherMin, Slots.wxEff(s)) && gate(2) -> { lastRun[2] = now; wxPending = false; busyUntil = now + 90_000; pushWeather() }
            s.weatherOn && wxPending && now >= readyAt + 180_000 && Slots.far(curMin, Slots.others(s)) -> { lastRun[2] = now; wxPending = false; busyUntil = now + 90_000; pushWeather() }
            slot(s.locMin, Slots.LOC_OFF) && gate(3) -> { lastRun[3] = now; busyUntil = now + 90_000; sendAddress() }
        }
    }
    private fun scheduleTicks() {
        main.removeCallbacks(syncTick); main.removeCallbacks(monTick); main.removeCallbacks(weatherTick); main.removeCallbacks(sched)
        main.postDelayed(sched, 30_000)
    }

    private fun onReady() {
        AppBus.log("ساعت آماده است")
        sendTime()
        runSync()
        val now = System.currentTimeMillis()
        readyAt = now; lastRun[0] = now
        resetMsgBudget()
        main.postDelayed({ MusicControl.resend() }, 20_000)
        if (Prefs.s.antiLost) ble.sendJob(listOf(byteArrayOf(0x70, 1)), Y29Ble.P_NORMAL, 0)
        fun ok(p: String) = checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
        AppBus.log("مجوزهای تماس: وضعیت تلفن=${ok(android.Manifest.permission.READ_PHONE_STATE)} سابقه=${ok(android.Manifest.permission.READ_CALL_LOG)} مخاطبین=${ok(android.Manifest.permission.READ_CONTACTS)} تماس‌خروجی=${ok(android.Manifest.permission.PROCESS_OUTGOING_CALLS)}")
        wxPending = Prefs.s.weatherOn && now - Prefs.raw.getLong("lastWx", 0L) > Prefs.s.weatherMin * 60_000L
        busyUntil = now + 90_000
    }

    // ---------- actions ----------
    fun sendRaw(b: ByteArray) {
        if (ble.ready) ble.sendRaw(b) else AppBus.log("ساعت متصل نیست")
    }

    private fun runSync() {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست؛ بعد از اتصال همگام می‌شود"); return }
        if (dial.busy) { AppBus.log("انتقال واچ‌فیس در جریان است؛ همگام‌سازی بعداً"); return }
        AppBus.log("همگام‌سازی…")
        ble.send(0x14)
        ble.send(0x31, 0x01) // live step push
        val today = LocalDate.now()
        for (i in 0..1) {
            val d = today.minusDays(i.toLong())
            val y = d.year - 2000
            if (i == 0) ble.send(0x13, y, d.monthValue, d.dayOfMonth)
            ble.send(0x16, y, d.monthValue, d.dayOfMonth)
            ble.send(0x15, y, d.monthValue, d.dayOfMonth)
        }
        main.postDelayed({ doFlush() }, 7 * Y29Ble.GAP_MS + 2500)
    }

    private fun scheduleFlush(delayMs: Long = 60_000) {
        if (flushPending) return
        flushPending = true
        main.postDelayed({ flushPending = false; doFlush() }, delayMs)
    }

    private fun doFlush() {
        scope.launch {
            val n = health.flush(AppBus::log)
            AppBus.update {
                it.copy(
                    lastSync = System.currentTimeMillis(),
                    lastHc = when {
                        n < 0 -> "نیاز به مجوز/خطا"
                        n == 0 -> "داده‌ی جدیدی نبود"
                        else -> "$n رکورد نوشته شد"
                    }
                )
            }
        }
    }

    fun sendTime() {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست"); return }
        val is24 = android.text.format.DateFormat.is24HourFormat(this)
        ble.sendJob(listOf(Protocol.timeFrame(is24, Prefs.s.lang)), Y29Ble.P_REPLY, Y29Ble.K_TIME, replace = true)
        AppBus.log("زمان و تاریخ گوشی به ساعت ارسال شد")
    }

    private var phase = 0 // 0 idle, 1 heart rate, 2 SpO2
    private var gen = 0

    fun measureNow() {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست"); return }
        if (phase != 0 || dial.busy) return
        startHr()
    }

    // The watch reports the value (E1) ~30 s after start; we stop right after it, with a timeout as safety net.
    private fun startHr() {
        phase = 1; val g = ++gen
        AppBus.update { it.copy(measuring = "در حال اندازه‌گیری ضربان…") }
        ble.send(0x60, 0, 1)
        main.postDelayed({ if (phase == 1 && gen == g) endHr() }, 75_000)
    }

    private fun endHr() {
        ble.send(0x60, 0, 0)
        phase = 0; val g = ++gen
        main.postDelayed({ if (phase == 0 && gen == g) startSpo2() }, 5_000)
    }

    private fun startSpo2() {
        phase = 2; val g = ++gen
        AppBus.update { it.copy(measuring = "در حال اندازه‌گیری اکسیژن…") }
        ble.send(0x60, 2, 1)
        main.postDelayed({ if (phase == 2 && gen == g) endSpo2() }, 60_000)
    }

    private fun endSpo2() {
        ble.send(0x60, 2, 0)
        phase = 0; gen++
        AppBus.update { it.copy(measuring = "") }
        scheduleFlush(3000)
    }

    private suspend fun location(): Pair<Double, Double>? {
        val fresh = LocationHelper.fresh(this)
        if (fresh != null) {
            val s = Prefs.s
            if (s.lat == null || s.lon == null || abs(s.lat - fresh.first) > 0.01 || abs(s.lon - fresh.second) > 0.01) {
                Prefs.update { it.copy(lat = fresh.first, lon = fresh.second) }
            }
            return fresh
        }
        val s = Prefs.s
        return if (s.lat != null && s.lon != null) s.lat to s.lon else null
    }

    private var lastWeatherAt = 0L

    fun pushWeather(testCode: Int? = null) {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست"); return }
        if (dial.busy) { AppBus.log("انتقال واچ‌فیس در جریان است"); return }
        if (phase != 0) { AppBus.log("آب‌وهوا: اندازه‌گیری در جریان است؛ بعداً ارسال می‌شود"); return }
        val gap = System.currentTimeMillis() - lastWeatherAt
        if (gap < 60_000) { AppBus.log("آب‌وهوا: حداقل ۶۰ ثانیه بین دو ارسال لازم است (برای جلوگیری از ریست ساعت)"); return }
        lastWeatherAt = System.currentTimeMillis()
        scope.launch {
            try {
                val frame: ByteArray
                val label: String
                if (testCode != null) {
                    val d = WDay(testCode, 25, 15)
                    frame = Protocol.weatherFrame(WeatherResult(20, testCode, listOf(d, d, d, d)))
                    label = "تست کد $testCode"
                } else {
                    val loc = location()
                    if (loc == null) { AppBus.log("مکان مشخص نیست؛ GPS گوشی را روشن کن"); return@launch }
                    val r = withContext(Dispatchers.IO) { WeatherClient.fetch(loc.first, loc.second) }
                    frame = Protocol.weatherFrame(r)
                    label = "${r.curTemp}° (امروز ${r.days[0].min}..${r.days[0].max}°)"
                }
                ble.sendJob(listOf(frame), Y29Ble.P_NORMAL, Y29Ble.K_WX, before = 3_000, after = 20_000, replace = true)
                if (testCode == null) Prefs.raw.edit().putLong("lastWx", System.currentTimeMillis()).apply()
                AppBus.update { it.copy(weather = label) }
                AppBus.log("آب‌وهوا ارسال شد: $label")
            } catch (e: Exception) {
                AppBus.log("خطا در آب‌وهوا: $e")
            }
        }
    }

    /** Answer to the watch's GPS request (06 00): street/city text + qibla direction. Also used from the tools tab. */
    fun sendAddress(manual: String? = null) {
        if (!ble.ready) { AppBus.log("ساعت متصل نیست"); return }
        scope.launch {
            var loc: Pair<Double, Double>? = null
            val text = manual ?: run {
                AppBus.log("در حال گرفتن موقعیت…")
                loc = location()
                val l = loc
                if (l == null) null else withContext(Dispatchers.IO) { LocationHelper.street(this@SyncService, l.first, l.second) }
            }
            if (text.isNullOrBlank()) { AppBus.log("آدرس پیدا نشد (GPS/مجوز مکان/اینترنت را چک کن)"); return@launch }
            ble.sendJob(Protocol.addressFrames(text) + listOfNotNull(loc?.let { Protocol.qiblaFrame(Protocol.qiblaDeg(it.first, it.second)) }), Y29Ble.P_REPLY, Y29Ble.K_ADDR, replace = true)
            AppBus.update { it.copy(address = text) }
            AppBus.log("آدرس ارسال شد: $text")
        }
    }

    // ---------- watch face API ----------
    /** Phone notification / incoming call text to the watch. type: 0 = call, 4 = WhatsApp, 12 = SMS/messages (others unverified). */
    // Messages are queued and sent one at a time, >= 4 s apart (Fere Fit also queues them); a burst of long messages probably hung the watch.
    @Volatile private var msgFrames = 0
    /** In two watch resets (about 51 and 47 message frames since the last reset) the watch hung; cap frames per session as a precaution (unproven hypothesis: its message buffer overflows). */
    fun resetMsgBudget() { msgFrames = 0; AppBus.update { it.copy(msgUsed = 0) } }
    fun notice(type: Int, text: String) {
        if (!ble.ready || dial.busy) { AppBus.log("اعلان ارسال نشد (ساعت آماده نیست)"); return }
        val fr = Protocol.msgFrames(type, text)
        if (msgFrames + fr.size > Prefs.s.msgBudget) { AppBus.log("سقف پیام‌های ساعت پر است (${msgFrames}/${Prefs.s.msgBudget} فریم)؛ پیام ارسال نشد"); return }
        msgFrames += fr.size; AppBus.update { it.copy(msgUsed = msgFrames) }
        ble.sendJob(fr, Y29Ble.P_MSG, Y29Ble.K_MSG, after = 4_000, maxJobs = 5)
        busyUntil = maxOf(busyUntil, System.currentTimeMillis() + 60_000)
        AppBus.log("اعلان در صف: نوع $type — ${Protocol.limitBytes(Protocol.clean(text), 60)}")
    }
    /** Day totals that survive a watch reset: when the watch counter drops, the last value is added to a stored base (UI only; Health Connect logic is separate). */
    private fun dayTotals(d: Daily): Daily {
        val key = "ui_${LocalDate.now()}"
        val p = Prefs.raw.getString(key, null)?.split(",")?.map { it.toLongOrNull() ?: 0L } ?: emptyList()
        fun g(i: Int) = p.getOrElse(i) { 0L }
        var bs = g(0); var bk = g(1); var bd = g(2)
        if (d.steps < g(3)) { bs += g(3); bk += g(4); bd += g(5) }
        Prefs.raw.edit().putString(key, "$bs,$bk,$bd,${d.steps},${d.kcal},${d.dist}").apply()
        return Daily(bs + d.steps, bk + d.kcal, bd + d.dist)
    }
    /** B5 <altitude m, 2 bytes BE> <pressure Pa, 3 bytes BE> (from FreeFitDevice.setAltitudeInfo). Effect on the watch is untested. */
    fun sendAltitude(alt: Int, pa: Int) {
        if (!ble.ready || dial.busy || phase != 0) return
        ble.sendJob(listOf(byteArrayOf(0xB5.toByte(), (alt shr 8).toByte(), alt.toByte(), (pa shr 16).toByte(), (pa shr 8).toByte(), pa.toByte())), Y29Ble.P_NORMAL, Y29Ble.K_ALT, replace = true)
        busyUntil = maxOf(busyUntil, System.currentTimeMillis() + 60_000)
    }
    private val sleepAll = HashMap<Long, SleepRec>()
    /** Sleep of the last 24 h from the watch's 0x95 records. Stage meaning is ASSUMED (1 light, 2 deep, 3 awake). */
    private fun updateSleepUi() {
        val nowS = System.currentTimeMillis() / 1000 + shiftSec()
        val rs = sleepAll.values.filter { it.ts in (nowS - 86400)..(nowS + 3600) }
        val deep = rs.filter { it.type == 2 }.sumOf { it.dur }; val light = rs.filter { it.type == 1 }.sumOf { it.dur }
        AppBus.update { it.copy(sleepMin = deep + light, sleepDeep = deep, sleepLight = light) }
    }
    fun callEvent(type: Int, number: String, name: String) {
        if (!ble.ready || dial.busy) { AppBus.log("تماس ارسال نشد (ساعت آماده نیست)"); return }
        val fr = Protocol.callFrame(type, number, name)
        ble.sendJob(listOf(fr), Y29Ble.P_CALL, Y29Ble.K_CALL, bypass = true)
        busyUntil = maxOf(busyUntil, System.currentTimeMillis() + 30_000)
        AppBus.log("تماس به ساعت: نوع $type — $name $number")
    }
    fun syncContacts(max: Int) {
        if (!ble.ready || dial.busy) { AppBus.log("ساعت آماده نیست"); return }
        Thread {
            try {
                val e = ContactSync.read(this, max); val fr = ContactSync.frames(e)
                main.post {
                    busyUntil = maxOf(busyUntil, System.currentTimeMillis() + fr.size * 450L + 60_000)
                    AppBus.log("همگام‌سازی مخاطبین: ${e.size} ورودی، ${fr.size} فریم")
                    fr.forEach { ble.sendRaw(it) }
                }
            } catch (ex: Exception) { AppBus.log("مخاطبین: $ex") }
        }.start()
    }
    fun dialInfo() { if (ble.ready) dial.requestInfo() else AppBus.log("ساعت متصل نیست") }
    fun dialList() { if (ble.ready) dial.requestList() else AppBus.log("ساعت متصل نیست") }
    fun dialDelete(id: String) { if (ble.ready) dial.delete(id) else AppBus.log("ساعت متصل نیست") }

    fun dialSendImage(bm: android.graphics.Bitmap, rotate: Int, position: Int, color: Int) {
        val i = dial.info
        if (i == null) { AppBus.update { it.copy(dialStatus = "اول «خواندن اطلاعات ساعت» را بزن") }; return }
        scope.launch {
            if (dial.isBlockMode()) {
                val bw = if (i.screenW > 0) i.screenW else 240
                val bh = if (i.screenH > 0) i.screenH else 240
                val sw = if (i.w > 0) i.w else 90
                val sh = if (i.h > 0) i.h else 90
                val bin = withContext(Dispatchers.Default) { DialImage.customBin(bm, bw, bh, sw, sh, i.corner, rotate) }
                dial.sendCustomBin(bin, 1, position, DialImage.color565(color))
            } else {
                if (i.w <= 0 || i.h <= 0) { AppBus.update { it.copy(dialStatus = "اندازه‌ی صفحه نامعلوم است") }; return@launch }
                val bytes = withContext(Dispatchers.Default) { DialImage.toRgb565(bm, i.w, i.h, rotate) }
                dial.sendImage(bytes, 1, position, DialImage.color565(color))
            }
        }
    }

    fun dialSendDemo(rotate: Int, position: Int, color: Int) {
        val i = dial.info
        if (i == null) { AppBus.update { it.copy(dialStatus = "اول «خواندن اطلاعات ساعت» را بزن") }; return }
        val w = if (i.screenW > 0) i.screenW else if (i.w > 0) i.w else 240
        val h = if (i.screenH > 0) i.screenH else if (i.h > 0) i.h else 240
        dialSendImage(DialImage.demo(w, h), rotate, position, color)
    }

    fun dialSendBin(bin: ByteArray) { dial.sendBin(bin) }

    // ---------- parsing ----------
    private fun shiftSec(): Long = (Prefs.s.shiftHours * 3600).toLong()

    private fun onPacket(b: ByteArray) {
        AppBus.log("← " + hex(b))
        if (b.isEmpty()) return
        try {
            when (Protocol.u8(b, 0)) {
                0x94 -> if (b.size >= 2) { val p = Protocol.u8(b, 1); AppBus.update { it.copy(battery = p) }; if (Prefs.s.alertsOn && p in 1..15) lowBattery(p) }
                0x99 -> if (Prefs.s.musicOn && b.size >= 2) MusicControl.handle(this, Protocol.u8(b, 1))
                0x41 -> if (Prefs.s.musicOn && b.size >= 3 && Protocol.u8(b, 1) == 4) {
                    val am = getSystemService(android.media.AudioManager::class.java)
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Protocol.u8(b, 2).coerceIn(0, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)), android.media.AudioManager.FLAG_SHOW_UI)
                }
                0x53 -> if (Prefs.s.findPhoneOn && b.size >= 2) { if (Protocol.u8(b, 1) != 0) Alerts.ring(this) else Alerts.stopRing(this) }
                0x72 -> if (Prefs.s.alertsOn && b.size >= 4 && Protocol.u8(b, 1) == 2 && Protocol.u8(b, 2) == 3 && Protocol.u8(b, 3) == 4) lowBattery(-1)
                0xF0 -> if (Prefs.s.alertsOn && b.size >= 2 && Protocol.u8(b, 1) == 1) Alerts.notify(this, 44, "ساعت از گوشی دور شد", "هشدار دوری از ساعت دریافت شد")
                0xD1 -> AppBus.log("پاسخ پیدا کردن ساعت: ${if (b.size >= 2) Protocol.u8(b, 1) else -1}")
                0xB2, 0xB3 -> if (b.size >= 12 && Protocol.u8(b, 1) == 1) {
                    val d = Daily(Protocol.u32(b, 2), Protocol.u16(b, 6).toLong(), Protocol.u32(b, 8))
                    health.daily[LocalDate.now()] = d
                    val t = dayTotals(d); AppBus.update { it.copy(steps = t.steps, kcal = t.kcal, dist = t.dist) }
                    scheduleFlush()
                }
                0x93 -> if (b.size >= 15 && Protocol.u8(b, 4) == 0xFF) {
                    val date = LocalDate.of(2000 + Protocol.u8(b, 1), Protocol.u8(b, 2), Protocol.u8(b, 3))
                    val d = Daily(Protocol.u32(b, 5), Protocol.u16(b, 9).toLong(), Protocol.u32(b, 11))
                    if (date == LocalDate.now() && (d.steps > 0 || d.dist > 0)) {
                        health.daily[date] = d
                        val t = dayTotals(d); AppBus.update { it.copy(steps = t.steps, kcal = t.kcal, dist = t.dist) }
                    }
                }
                0x96 -> if (b.size >= 19 && !(Protocol.u8(b, 1) == 0xFF && Protocol.u8(b, 2) == 0xFF)) {
                    for (off in intArrayOf(3, 11)) {
                        val ts = Protocol.u32(b, off)
                        if (ts == 0L) continue
                        val m = Meas(ts, Protocol.u8(b, off + 4), Protocol.u8(b, off + 5), Protocol.u8(b, off + 6), Protocol.u8(b, off + 7))
                        health.meas[ts] = m
                        val ms = (ts - shiftSec()) * 1000
                        AppBus.update {
                            var n = it
                            if (m.hr in 30..220 && ms > n.hrTime) n = n.copy(hr = m.hr, hrTime = ms)
                            if (m.spo2 in 70..100 && ms > n.spo2Time) n = n.copy(spo2 = m.spo2, spo2Time = ms)
                            n
                        }
                    }
                }
                0x95 -> if (b.size >= 15 && !(Protocol.u8(b, 1) == 0xFF && Protocol.u8(b, 2) == 0xFF)) {
                    // a 0x95 frame carries two 6-byte records (ts4, minutes, type) at offsets 3 and 9
                    for (o in intArrayOf(3, 9)) {
                        val ts = Protocol.u32(b, o)
                        if (ts > 0 && o + 5 < b.size) { val r = SleepRec(ts, Protocol.u8(b, o + 4), Protocol.u8(b, o + 5)); health.sleeps.add(r); sleepAll[ts] = r }
                    }
                    updateSleepUi()
                }
                0xE1 -> if (b.size >= 5) {
                    val hr = Protocol.u8(b, 1); val sbp = Protocol.u8(b, 2); val dbp = Protocol.u8(b, 3); val sp = Protocol.u8(b, 4)
                    if (hr in 30..220 || sp in 70..100) {
                        val nowS = System.currentTimeMillis() / 1000 + shiftSec()
                        health.meas[nowS] = Meas(nowS, hr, sbp, dbp, sp)
                        val ms = System.currentTimeMillis()
                        AppBus.update {
                            var n = it
                            if (hr in 30..220) n = n.copy(hr = hr, hrTime = ms)
                            if (sp in 70..100) n = n.copy(spo2 = sp, spo2Time = ms)
                            n
                        }
                        scheduleFlush(5000)
                    }
                    if (phase == 1 && hr in 30..220) endHr()
                    else if (phase == 2 && sp in 70..100) endSpo2()
                }
                0xE4 -> dial.onPacket(b)
                0x0D -> sendTime()
                0x06, 0xBA -> if (b.size >= 2 && Protocol.u8(b, 1) == 0 && Prefs.s.addressOn) sendAddress()
            }
        } catch (e: Exception) {
            AppBus.log("خطا در پردازش: $e")
        }
    }
}
