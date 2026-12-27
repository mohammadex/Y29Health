@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.y29health

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val hc by lazy { HealthWriter(this) }
    private var hcOk by mutableStateOf<Boolean?>(null)
    private var pickedBitmap by mutableStateOf<Bitmap?>(null)
    private val faces = mutableStateListOf<Face>()
    private fun refreshFaces() { faces.clear(); faces.addAll(FaceLibrary.list(this)) }

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) pickedBitmap = loadBitmap(uri)
    }
    private val binPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val bytes = try { contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Exception) { null }
            if (bytes == null || bytes.isEmpty()) toast("فایل خوانده نشد")
            else {
                FaceLibrary.addBin(this, bytes, "فایل ${faces.size + 1} (.bin ${bytes.size / 1024}KB)")
                refreshFaces()
                toast("به کتابخانه اضافه شد؛ از بخش «کتابخانه» نصبش کن")
            }
        }
    }

    private fun rotateBmp(b: Bitmap, deg: Int): Bitmap =
        if (deg % 360 == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(deg.toFloat()) }, true)

    /** Renders exactly what the user sees in the crop circle into a square bitmap. */
    private fun renderCrop(src: Bitmap, boxPx: Int, scale: Float, ox: Float, oy: Float, out: Int): Bitmap {
        val bmp = Bitmap.createBitmap(out, out, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(android.graphics.Color.BLACK)
        val f = out.toFloat() / boxPx
        val k0 = maxOf(boxPx.toFloat() / src.width, boxPx.toFloat() / src.height)
        val m = android.graphics.Matrix()
        m.postTranslate(-src.width / 2f, -src.height / 2f)
        m.postScale(k0 * scale * f, k0 * scale * f)
        m.postTranslate(out / 2f + ox * f, out / 2f + oy * f)
        c.drawBitmap(src, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return bmp
    }

    private fun loadBitmap(uri: Uri): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (o.outWidth / sample > 1600 || o.outHeight / sample > 1600) sample *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
    } catch (e: Exception) { null }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startSvc() }
    private val hcLauncher = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { g ->
        AppBus.log("Health Connect: ${g.size}/${HealthWriter.PERMS.size} مجوز")
        refreshHc()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        refreshFaces()
        setContent {
            AppTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { Root() }
            }
        }
        if (Prefs.s.autoStart) ensureAndStart()
    }

    override fun onResume() {
        super.onResume()
        refreshHc()
    }

    private fun refreshHc() {
        lifecycleScope.launch {
            hcOk = try { hc.available() && hc.hasPermissions() } catch (e: Exception) { false }
        }
    }

    private fun requiredPerms(): List<String> {
        val l = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            l.add(Manifest.permission.BLUETOOTH_SCAN); l.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else l.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        l.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        l.add(Manifest.permission.ACCESS_FINE_LOCATION)
        return l.distinct()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun ensureAndStart() {
        val missing = requiredPerms().filter { !granted(it) }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray()) else startSvc()
    }

    private fun startSvc() {
        val ok = if (Build.VERSION.SDK_INT >= 31) granted(Manifest.permission.BLUETOOTH_CONNECT) else true
        if (ok) SyncService.start(this) else toast("مجوز بلوتوث لازم است")
    }

    private fun stopSvc() { stopService(Intent(this, SyncService::class.java)) }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun withSvc(f: (SyncService) -> Unit) {
        val s = SyncService.instance
        if (s == null) toast("اول همگام‌سازی پس‌زمینه را روشن کن") else f(s)
    }

    private fun requestHc() {
        if (!hc.available()) toast("Health Connect روی این گوشی در دسترس نیست") else hcLauncher.launch(HealthWriter.PERMS)
    }

    private fun refreshLocation() {
        val l = LocationHelper.lastKnown(this)
        if (l == null) toast("مکان پیدا نشد؛ GPS و مجوز مکان را چک کن")
        else { Prefs.update { it.copy(lat = l.first, lon = l.second) }; toast("مکان به‌روز شد") }
    }

    private fun batterySettings() {
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) toast("بهینه‌سازی باتری برای برنامه خاموش است. در سامسونگ: باتری ← بدون محدودیت را هم بزن")
        else toast("اجازه را بده؛ اگر پنجره باز نشد در صفحه‌ی بعد باتری ← بدون محدودیت را انتخاب کن")
        val tries = listOf(
            { Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")) },
            { Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
            { Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")) })
        for (t in tries) { try { startActivity(t()); return } catch (_: Exception) {} }
    }

    private fun copyLog(ui: UiState) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("log", ui.log.joinToString("\n")))
        toast("لاگ کپی شد")
    }

    private fun resched() { if (SyncService.instance != null) SyncService.start(this, SyncService.A_RESCHEDULE) }

    // ======================= UI =======================
    @Composable
    private fun AppTheme(content: @Composable () -> Unit) {
        val dark = isSystemInDarkTheme()
        val ctx = LocalContext.current
        fun C(v: Long) = androidx.compose.ui.graphics.Color(v)
        val white = androidx.compose.ui.graphics.Color.White
        val scheme = darkColorScheme(
            primary = C(0xFF2D8CFF), onPrimary = white, secondary = C(0xFF00E5FF), onSecondary = C(0xFF001018),
            background = C(0xFF050B1F), onBackground = C(0xFFE8EEFF), surface = C(0xFF081330), onSurface = C(0xFFE8EEFF),
            surfaceVariant = C(0xFF0E1F47), onSurfaceVariant = C(0xFFE8EEFF), secondaryContainer = C(0xFF11285C), onSecondaryContainer = C(0xFFE8EEFF),
            primaryContainer = C(0xFF0F3A7A), onPrimaryContainer = white, errorContainer = C(0xFF5A1530), onErrorContainer = white)
        MaterialTheme(colorScheme = scheme, content = content)
    }

    @Composable
    private fun Root() {
        val ui by AppBus.state.collectAsStateWithLifecycle()
        val st by Prefs.flow.collectAsStateWithLifecycle()
        var tab by remember { mutableIntStateOf(0) }
        var sub by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        androidx.activity.compose.BackHandler(enabled = sub != null) { sub = null }
        val titles = listOf("خانه", "آمار", "دستگاه", "بیشتر")
        val icons = listOf("🏠", "📊", "⌚", "⋯")
        fun C(v: Long) = androidx.compose.ui.graphics.Color(v)
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(C(0xFF0B1E4D), C(0xFF050B1F))))) {
            Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, contentColor = MaterialTheme.colorScheme.onBackground, bottomBar = {
                NavigationBar(containerColor = C(0xFF081330)) {
                    titles.forEachIndexed { i, t ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i; sub = null }, icon = { Text(icons[i]) }, label = { Text(t) })
                    }
                }
            }) { pad ->
                Box(Modifier.padding(pad).fillMaxSize()) {
                    when (tab) {
                        0 -> Dashboard(ui, st) { t, sb -> tab = t; sub = sb }
                        1 -> StatsTab(ui, st)
                        2 -> Column(Modifier.fillMaxSize()) { Box(Modifier.padding(12.dp)) { DeviceHeader(ui) }; Box(Modifier.weight(1f)) { DialTab(ui) } }
                        else -> when (sub) {
                            "sport" -> SubScreen("ورزش", { sub = null }) { SportTab() }
                            "settings" -> SubScreen("تنظیمات", { sub = null }) { SettingsTab(st) }
                            "tools" -> SubScreen("ابزار", { sub = null }) { ToolsTab() }
                            "log" -> SubScreen("لاگ", { sub = null }) { LogTab(ui) }
                            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("بیشتر", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                                MoreRow("🏃", "ورزش (پیاده‌روی، خانه، اسکیت)") { sub = "sport" }
                                MoreRow("⚙️", "تنظیمات") { sub = "settings" }
                                MoreRow("🛠", "ابزار") { sub = "tools" }
                                MoreRow("📜", "لاگ") { sub = "log" }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
        Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x3300E5FF)), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                content()
            }
        }
    }

    @Composable
    private fun StatCard(title: String, value: String, sub: String, modifier: Modifier = Modifier) {
        Card(modifier, shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp), border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x3300E5FF)), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(sub, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun StepRing(steps: Long, goal: Int) {
        val frac = (steps.toFloat() / goal.coerceAtLeast(1)).coerceIn(0f, 1f)
        val track = MaterialTheme.colorScheme.surface
        val prog = MaterialTheme.colorScheme.primary
        Box(Modifier.size(190.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val sw = 18.dp.toPx()
                val sz = Size(size.width - sw, size.height - sw)
                val tl = Offset(sw / 2, sw / 2)
                drawArc(color = track, startAngle = -90f, sweepAngle = 360f, useCenter = false, topLeft = tl, size = sz, style = Stroke(width = sw, cap = StrokeCap.Round))
                drawArc(color = prog, startAngle = -90f, sweepAngle = 360f * frac, useCenter = false, topLeft = tl, size = sz, style = Stroke(width = sw, cap = StrokeCap.Round))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$steps", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Text("از $goal قدم", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    private fun ago(ms: Long): String {
        if (ms <= 0) return "—"
        val m = (System.currentTimeMillis() - ms) / 60000
        return when {
            m < 1 -> "همین الان"
            m < 60 -> "$m دقیقه پیش"
            m < 1440 -> "${m / 60} ساعت پیش"
            else -> "${m / 1440} روز پیش"
        }
    }

    @Composable
    private fun WatchHero(ui: UiState) {
        fun C(v: Long) = androidx.compose.ui.graphics.Color(v)
        var t by remember { androidx.compose.runtime.mutableStateOf("") }
        LaunchedEffect(Unit) { while (true) { t = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date()); kotlinx.coroutines.delay(15000) } }
        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(230.dp)) {
                val r = size.minDimension / 2
                drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(listOf(C(0x6600E5FF), C(0x002D8CFF))), radius = r)
                drawCircle(androidx.compose.ui.graphics.Brush.sweepGradient(listOf(C(0xFF00E5FF), C(0xFF2D8CFF), C(0xFF7A3DFF), C(0xFF00E5FF))), radius = r * 0.8f, style = androidx.compose.ui.graphics.drawscope.Stroke(5.dp.toPx()))
            }
            Box(Modifier.size(150.dp).clip(CircleShape).background(C(0xFF000000)).border(2.dp, C(0xFF1B3A7A), CircleShape), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(t, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color.White)
                    Text(if (ui.battery >= 0) "🔋 ${ui.battery}%" else "—", style = MaterialTheme.typography.bodyMedium, color = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
    }

    @Composable
    private fun Tile(icon: String, label: String, modifier: Modifier, onClick: () -> Unit) {
        Card(modifier.clickable { onClick() }, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x3300E5FF)),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(icon, style = MaterialTheme.typography.headlineSmall); Text(label, style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    @Composable
    private fun Dashboard(ui: UiState, st: Settings, go: (Int, String?) -> Unit) {
        val ok = androidx.compose.ui.graphics.Color(0xFF3DDC84); val bad = androidx.compose.ui.graphics.Color(0xFFFF5C7A)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Y29 Health", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(if (ui.connected) "● متصل" else "● قطع", color = if (ui.connected) ok else bad, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = { go(3, "settings") }) { Text("⚙️") }
            }
            WatchHero(ui)
            Text("HOCO Y29", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (ui.battery >= 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(progress = ui.battery / 100f, modifier = Modifier.width(140.dp)); Text("  ${ui.battery}%")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile("⌚", "واچ‌فیس", Modifier.weight(1f)) { go(2, null) }
                Tile("❤️", "سلامت", Modifier.weight(1f)) { go(1, null) }
                Tile("🏃", "ورزش", Modifier.weight(1f)) { go(3, "sport") }
                Tile("⚙️", "تنظیمات", Modifier.weight(1f)) { go(3, "settings") }
            }
            Section("😴 خواب (۲۴ ساعت اخیر)") {
                if (ui.sleepMin > 0) {
                    Text("${ui.sleepMin / 60} ساعت و ${ui.sleepMin % 60} دقیقه", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("سبک ${ui.sleepLight} دقیقه  •  عمیق ${ui.sleepDeep} دقیقه (برچسب مرحله‌ها هنوز تأیید نشده)", style = MaterialTheme.typography.bodySmall)
                } else Text("داده‌ای نیست (بعد از همگام‌سازی نمایش داده می‌شود)", style = MaterialTheme.typography.bodySmall)
            }
            Section("👟 فعالیت امروز") {
                Text("${ui.steps}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("قدم  •  هدف ${st.stepGoal}", style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = (ui.steps.toFloat() / st.stepGoal.coerceAtLeast(1)).coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("❤️ ضربان قلب", if (ui.hr > 0) "${ui.hr}" else "—", ago(ui.hrTime), Modifier.weight(1f))
                StatCard("🩸 اکسیژن خون", if (ui.spo2 > 0) "${ui.spo2}٪" else "—", ago(ui.spo2Time), Modifier.weight(1f))
            }
            Section("وضعیت همگام‌سازی") {
                Text("آخرین همگام‌سازی: ${ago(ui.lastSync)}")
                if (ui.lastHc.isNotEmpty()) Text("Health Connect: ${ui.lastHc}", style = MaterialTheme.typography.bodySmall)
                if (ui.measuring.isNotEmpty()) Text(ui.measuring, color = MaterialTheme.colorScheme.primary)
                if (ui.weather.isNotEmpty()) Text("آب‌وهوا روی ساعت: ${ui.weather}", style = MaterialTheme.typography.bodySmall)
                if (ui.address.isNotEmpty()) Text("آدرس روی ساعت: ${ui.address}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { withSvc { SyncService.start(this@MainActivity, SyncService.A_SYNC) } }) { Text("همگام‌سازی الان") }
                    OutlinedButton(onClick = { withSvc { it.measureNow() } }) { Text("اندازه‌گیری الان") }
                }
            }

            if (hcOk != true) {
                Section("Health Connect") {
                    Text("برای ارسال داده‌ها به Samsung Health باید مجوز Health Connect داده شود.", style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { requestHc() }) { Text("دادن مجوز") }
                }
            }
        }
    }

    @Composable
    private fun StatsTab(ui: UiState, st: Settings) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("سلامت امروز", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Section("👟 قدم‌ها") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { StepRing(ui.steps, st.stepGoal) }
            }
            Section("😴 خواب (۲۴ ساعت اخیر)") {
                if (ui.sleepMin > 0) {
                    Text("${ui.sleepMin / 60} ساعت و ${ui.sleepMin % 60} دقیقه", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("سبک ${ui.sleepLight} دقیقه  •  عمیق ${ui.sleepDeep} دقیقه", style = MaterialTheme.typography.bodySmall)
                } else Text("داده‌ای نیست", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("🔥 کالری", "${ui.kcal}", "کیلوکالری", Modifier.weight(1f))
                StatCard("📍 مسافت", "%.2f".format(ui.dist / 1000.0), "کیلومتر", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard("❤️ ضربان قلب", if (ui.hr > 0) "${ui.hr}" else "—", ago(ui.hrTime), Modifier.weight(1f))
                StatCard("🩸 اکسیژن خون", if (ui.spo2 > 0) "${ui.spo2}٪" else "—", ago(ui.spo2Time), Modifier.weight(1f))
            }
        }
    }

    @Composable
    private fun DeviceHeader(ui: UiState) {
        Section("HOCO Y29") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (ui.connected) "● متصل" else "● قطع", color = if (ui.connected) androidx.compose.ui.graphics.Color(0xFF3DDC84) else androidx.compose.ui.graphics.Color(0xFFFF5C7A))
                    Text(ui.status, style = MaterialTheme.typography.bodySmall)
                    if (ui.battery >= 0) LinearProgressIndicator(progress = ui.battery / 100f, modifier = Modifier.fillMaxWidth(0.8f).padding(top = 6.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    OutlinedButton(onClick = { SyncService.instance?.findWatch(true) }) { Text("🔔 پیدا کردن ساعت") }
                    OutlinedButton(onClick = { SyncService.instance?.findWatch(false) }) { Text("توقف") }
                    Text("پس‌زمینه", style = MaterialTheme.typography.labelSmall)
                    Switch(checked = ui.running, onCheckedChange = { if (it) ensureAndStart() else stopSvc() })
                }
            }
        }
    }

    @Composable
    private fun MoreRow(icon: String, title: String, onClick: () -> Unit) {
        Card(Modifier.fillMaxWidth().clickable { onClick() }, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x3300E5FF)),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(icon, style = MaterialTheme.typography.titleLarge); Spacer(Modifier.width(14.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)); Text("‹")
            }
        }
    }

    @Composable
    private fun SubScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBack) { Text("→") }; Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.weight(1f)) { content() }
        }
    }

    @Composable
    private fun DialTab(ui: UiState) {
        var rot by remember { mutableIntStateOf(0) }
        var pos by remember { mutableIntStateOf(5) }
        var cScale by remember { mutableFloatStateOf(1f) }
        var cOx by remember { mutableFloatStateOf(0f) }
        var cOy by remember { mutableFloatStateOf(0f) }
        var boxPx by remember { mutableIntStateOf(0) }
        LaunchedEffect(pickedBitmap) { cScale = 1f; cOx = 0f; cOy = 0f }
        var colorIdx by remember { mutableIntStateOf(0) }
        var delId by remember { mutableStateOf("") }
        var faceName by remember { mutableStateOf("") }
        val colors = listOf("سفید" to 0xFFFFFFFF.toInt(), "سیاه" to 0xFF000000.toInt(), "قرمز" to 0xFFFF1744.toInt(),
            "سبز" to 0xFF00E676.toInt(), "آبی" to 0xFF2979FF.toInt(), "زرد" to 0xFFFFEA00.toInt())
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("واچ‌فیس (آزمایشی)", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Section("۱) اطلاعات ساعت") {
                Text("اول این را بزن: اندازه‌ی صفحه، حالت و حافظه‌ی انتقال از ساعت خوانده می‌شود.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { withSvc { it.dialInfo() } }) { Text("خواندن اطلاعات ساعت") }
                    OutlinedButton(onClick = { withSvc { it.dialList() } }) { Text("لیست واچ‌فیس‌ها") }
                }
                if (ui.dialInfo.isNotEmpty()) Text(ui.dialInfo, style = MaterialTheme.typography.bodySmall)
                if (ui.dialIds.isNotEmpty()) Text("نصب‌شده‌ها: ${ui.dialIds}", style = MaterialTheme.typography.bodySmall)
            }
            Section("کتابخانه‌ی من (چند واچ‌فیس ذخیره و هر وقت خواستی نصب کن)") {
                if (faces.isEmpty()) Text("هنوز چیزی ذخیره نشده. از بخش پایین یک طرح بساز و «ذخیره در کتابخانه» را بزن.", style = MaterialTheme.typography.bodySmall)
                faces.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val thumb = remember(f.id) { if (f.kind == "image") FaceLibrary.image(this@MainActivity, f.id) else null }
                        if (thumb != null) Image(bitmap = thumb.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp).clip(CircleShape))
                        else Text("BIN", fontWeight = FontWeight.Bold, modifier = Modifier.size(64.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, fontWeight = FontWeight.Bold)
                            Text(if (f.kind == "image") "عکس • موقعیت ${f.pos}" else "فایل کامل", style = MaterialTheme.typography.bodySmall)
                        }
                        Button(onClick = {
                            if (f.kind == "image") {
                                val b = FaceLibrary.image(this@MainActivity, f.id)
                                if (b != null) withSvc { it.dialSendImage(b, 0, f.pos, f.color) } else toast("فایل پیدا نشد")
                            } else {
                                val b = FaceLibrary.bin(this@MainActivity, f.id)
                                if (b != null) withSvc { it.dialSendBin(b) } else toast("فایل پیدا نشد")
                            }
                        }) { Text("نصب") }
                        OutlinedButton(onClick = { FaceLibrary.delete(this@MainActivity, f.id); refreshFaces() }) { Text("حذف") }
                    }
                }
                Text("نصب هر واچ‌فیس حدود ۳۰ ثانیه طول می‌کشد و ساعت بعدش خودش ریست می‌شود (عادی است).", style = MaterialTheme.typography.bodySmall)
            }
            Section("۲) ساخت واچ‌فیس از عکس") {
                OutlinedButton(onClick = { imagePicker.launch("image/*") }) { Text("انتخاب عکس") }
                val src = remember(pickedBitmap, rot) { pickedBitmap?.let { rotateBmp(it, rot) } }
                if (src != null) {
                    Text("با دو انگشت بزرگ/کوچک کن و با یک انگشت جابه‌جا کن. فقط داخل دایره روی ساعت دیده می‌شود.", style = MaterialTheme.typography.bodySmall)
                    Box(
                        Modifier.size(260.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color.Black).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                            .onSizeChanged { boxPx = it.width }
                            .pointerInput(src) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    cScale = (cScale * zoom).coerceIn(0.15f, 10f)
                                    cOx += pan.x; cOy += pan.y
                                }
                            }
                    ) {
                        Image(
                            bitmap = src.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = cScale, scaleY = cScale, translationX = cOx, translationY = cOy)
                        )
                    }
                    OutlinedButton(onClick = { cScale = 1f; cOx = 0f; cOy = 0f }) { Text("بازنشانی برش") }
                }
                Text("چرخش تصویر", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 90, 180, 270).forEach { v -> FilterChip(selected = rot == v, onClick = { rot = v; cScale = 1f; cOx = 0f; cOy = 0f }, label = { Text("$v°") }) }
                }
                Text("جای ساعت روی صفحه (۱ تا ۵؛ پیش‌فرض خود Fere Fit ۵ است)", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (1..5).forEach { v -> FilterChip(selected = pos == v, onClick = { pos = v }, label = { Text("موقعیت $v") }) }
                }
                Text("رنگ متن ساعت", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    colors.forEachIndexed { i, (n, _) -> FilterChip(selected = colorIdx == i, onClick = { colorIdx = i }, label = { Text(n) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (src == null || boxPx <= 0) toast("اول یک عکس انتخاب کن")
                        else {
                            val cropped = renderCrop(src, boxPx, cScale, cOx, cOy, 240)
                            withSvc { it.dialSendImage(cropped, 0, pos, colors[colorIdx].second) }
                        }
                    }) { Text("ارسال به ساعت") }
                    OutlinedButton(onClick = { withSvc { it.dialSendDemo(0, pos, colors[colorIdx].second) } }) { Text("ارسال طرح آزمایشی") }
                }
                OutlinedTextField(value = faceName, onValueChange = { faceName = it }, singleLine = true, label = { Text("نام برای ذخیره در کتابخانه") })
                OutlinedButton(onClick = {
                    if (src == null || boxPx <= 0) toast("اول یک عکس انتخاب کن")
                    else {
                        val cropped = renderCrop(src, boxPx, cScale, cOx, cOy, 240)
                        FaceLibrary.addImage(this@MainActivity, cropped, faceName.ifBlank { "واچ‌فیس ${faces.size + 1}" }, pos, colors[colorIdx].second)
                        refreshFaces(); faceName = ""; toast("ذخیره شد")
                    }
                }) { Text("ذخیره در کتابخانه") }
            }
            Section("۳) افزودن فایل واچ‌فیس کامل (.bin)") {
                Text("فایل‌های آماده‌ی واچ‌فیس (فرمت اصلی ساعت). فقط وقتی فایل معتبر داری.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { binPicker.launch("*/*") }) { Text("انتخاب فایل .bin و افزودن به کتابخانه") }
            }
            Section("۴) حذف واچ‌فیس") {
                OutlinedTextField(value = delId, onValueChange = { delId = it }, singleLine = true, label = { Text("شناسه (از لیست بالا)") })
                OutlinedButton(onClick = { if (delId.isNotBlank()) withSvc { it.dialDelete(delId.trim()) } }) { Text("حذف") }
            }
            if (ui.dialStatus.isNotEmpty() || ui.dialProgress > 0f) {
                Section("وضعیت انتقال") {
                    Text(ui.dialStatus)
                    LinearProgressIndicator(progress = { ui.dialProgress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    @Composable
    private fun IntervalChips(options: List<Int>, selected: Int, suggested: Int, unit: String = "دقیقه", onSelect: (Int) -> Unit) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { v ->
                FilterChip(selected = v == selected, onClick = { onSelect(v) },
                    label = { Text(if (v == suggested) "$v $unit ★" else "$v $unit") })
            }
        }
    }

    @Composable
    private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }

    @Composable
    private fun SportTab() {
        val w by Workout.state.collectAsStateWithLifecycle()
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(w) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
        val scope = rememberCoroutineScope()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section("ورزش") {
                val cur = w
                if (cur == null) {
                    Text("نوع ورزش را انتخاب کن. پیاده‌روی و اسکیت با GPS گوشی مسافت می‌گیرند.", style = MaterialTheme.typography.bodySmall)
                    Workout.TYPES.forEachIndexed { i, t -> Button(onClick = { Workout.start(this@MainActivity, i) }, modifier = Modifier.fillMaxWidth()) { Text(t.label) } }
                } else {
                    val sec = ((now - cur.startMs) / 1000).coerceAtLeast(0)
                    Text(Workout.TYPES[cur.type].label, style = MaterialTheme.typography.titleLarge)
                    Text("%02d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                    if (Workout.TYPES[cur.type].gps) Text("مسافت: %.2f km".format(cur.distM / 1000), style = MaterialTheme.typography.titleMedium)
                    val alt by Altimeter.alt.collectAsStateWithLifecycle()
                    alt?.let { Text("ارتفاع (فشارسنج): %.0f m".format(it), style = MaterialTheme.typography.titleMedium) }
                    Button(onClick = { scope.launch { toast(Workout.stop(this@MainActivity)) } }, modifier = Modifier.fillMaxWidth()) { Text("پایان و ذخیره در Health Connect") }
                }
            }
        }
    }

    @Composable
    private fun SettingsTab(st: Settings) {
        var shiftText by remember { mutableStateOf(st.shiftHours.toString()) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Section("همگام‌سازی خودکار") {
                Text("هر چند دقیقه یک‌بار داده‌ها خوانده و در Health Connect نوشته شوند. ★ = پیشنهاد برنامه (تعادل بین باتری و به‌روز بودن)", style = MaterialTheme.typography.bodySmall)
                IntervalChips(listOf(5, 10, 15, 30, 60), st.syncMin, 15) { v -> Prefs.update { it.copy(syncMin = v) }; resched() }
                SwitchRow("اجرای خودکار بعد از روشن شدن گوشی", st.autoStart) { v -> Prefs.update { it.copy(autoStart = v) } }
                OutlinedButton(onClick = { batterySettings() }) { Text("جلوگیری از بسته شدن برنامه (باتری)") }
            }
            Section("اعلان‌ها و تماس روی ساعت") {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("ارسال نام و شماره‌ی تماس‌گیرنده به ساعت", Modifier.weight(1f)); Switch(checked = st.callOn, onCheckedChange = { v -> Prefs.update { it.copy(callOn = v) } }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("ارسال اعلان برنامه‌ها", Modifier.weight(1f)); Switch(checked = st.noticeOn, onCheckedChange = { v -> Prefs.update { it.copy(noticeOn = v) } }) }
                val sel = st.noticeApps.split(',').filter { it.isNotEmpty() }.toSet()
                var pick by remember { mutableStateOf(false) }
                val apps = remember { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }.distinctBy { it.second }.sortedBy { it.first.lowercase() } }
                OutlinedButton(onClick = { pick = !pick }) { Text("انتخاب برنامه‌ها (${sel.size} انتخاب‌شده) ${if (pick) "▲" else "▼"}") }
                if (pick) apps.forEach { (t, p) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t, Modifier.weight(1f))
                        Switch(checked = p in sel, onCheckedChange = { v -> Prefs.update { it.copy(noticeApps = (if (v) sel + p else sel - p).joinToString(",")) } })
                    }
                }
                OutlinedButton(onClick = { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) { Text("دسترسی به اعلان‌ها (یک‌بار فعال کن)") }
                val uiS by AppBus.state.collectAsStateWithLifecycle()
                Text("فریم پیام ارسال‌شده به ساعت: ${uiS.msgUsed} از ${st.msgBudget} (سقف محافظ برای جلوگیری از هنگ ساعت)", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { SyncService.instance?.resetMsgBudget(); toast("شمارنده صفر شد") }) { Text("پیام‌های ساعت را پاک کردم (ریست شمارنده)") }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("صف هوشمند ارسال به ساعت (اولویت: تماس ← پیام ← پاسخ ساعت ← کارهای زمان‌بندی‌شده)", Modifier.weight(1f)); Switch(checked = st.smartQueue, onCheckedChange = { v -> Prefs.update { it.copy(smartQueue = v) } }) }
                Text("سقف فریم پیام (بالاتر = پیام بیشتر، ولی ریسک هنگ بیشتر؛ ریست‌ها در حدود ۴۷ تا ۵۱ فریم بود)", style = MaterialTheme.typography.bodySmall)
                IntervalChips(listOf(24, 36, 42, 48), st.msgBudget, 36, "فریم") { v -> Prefs.update { it.copy(msgBudget = v) } }
                Text("تست نوع پیام (۱۰، ۱۳، ۱۶، ۱۷ فقط عمومی‌اند)", style = MaterialTheme.typography.bodySmall)
                IntervalChips(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 14, 15, 16, 17), -1, -1, "") { v -> SyncService.instance?.notice(v, "تست $v") }
                OutlinedButton(onClick = {
                    androidx.core.app.ActivityCompat.requestPermissions(this@MainActivity, arrayOf(android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.PROCESS_OUTGOING_CALLS), 78)
                }) { Text("مجوز تماس و مخاطبین (برای نمایش نام تماس‌گیرنده)") }
                val pg = { p: String -> androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, p) == android.content.pm.PackageManager.PERMISSION_GRANTED }
                fun mk(b: Boolean) = if (b) "✅" else "❌"
                Text("وضعیت مجوزها: تلفن ${mk(pg(android.Manifest.permission.READ_PHONE_STATE))}  سابقه‌ی تماس ${mk(pg(android.Manifest.permission.READ_CALL_LOG))}  مخاطبین ${mk(pg(android.Manifest.permission.READ_CONTACTS))}  تماس خروجی ${mk(pg(android.Manifest.permission.PROCESS_OUTGOING_CALLS))}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) }) { Text("باز کردن تنظیمات برنامه (اگر پنجره‌ی مجوز نیامد)") }
                Text("اگر مجوزها ❌ ماند: در صفحه‌ی بعد ⋮ بالا ← «Allow restricted settings»، بعد مجوزها ← تلفن، مخاطبین و سابقه‌ی تماس را «مجاز» کن.", style = MaterialTheme.typography.bodySmall)
                Text("تست تماس (نام «علی» روی ساعت می‌ماند تا تماس بعدی)", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { SyncService.instance?.callEvent(1, "09120000000", "علی") }) { Text("ورودی") }
                    OutlinedButton(onClick = { SyncService.instance?.callEvent(3, "09120000000", "علی") }) { Text("پاسخ") }
                    OutlinedButton(onClick = { SyncService.instance?.callEvent(4, "09120000000", "علی") }) { Text("پایان") }
                }
            }
            Section("پیدا کردن گوشی و هشدارها") {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("پیدا کردن گوشی از ساعت (زنگ بلند)", Modifier.weight(1f)); Switch(checked = st.findPhoneOn, onCheckedChange = { v -> Prefs.update { it.copy(findPhoneOn = v) } }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("کنترل موسیقی از ساعت و نمایش نام آهنگ (آزمایشی)", Modifier.weight(1f)); Switch(checked = st.musicOn, onCheckedChange = { v -> Prefs.update { it.copy(musicOn = v) } }) }
                OutlinedButton(onClick = { SyncService.instance?.sendMusicInfo("Test Artist", "Test Song") }) { Text("تست نام آهنگ روی ساعت") }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("هشدار باتری کم و قطع شدن ساعت", Modifier.weight(1f)); Switch(checked = st.alertsOn, onCheckedChange = { v -> Prefs.update { it.copy(alertsOn = v) } }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("هشدار دوری روی خود ساعت (فرمان ۷۰؛ آزمایشی)", Modifier.weight(1f)); Switch(checked = st.antiLost, onCheckedChange = { v -> Prefs.update { it.copy(antiLost = v) }; SyncService.instance?.let { s -> s.sendAntiLost(v) } }) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { Alerts.ring(this@MainActivity) }) { Text("تست زنگ گوشی") }
                    OutlinedButton(onClick = { Alerts.stopRing(this@MainActivity) }) { Text("توقف") }
                }
            }
            Section("ارسال زمان‌بندی‌شده‌ی موقعیت به ساعت") {
                IntervalChips(listOf(0, 30, 60, 120), st.locMin, 60) { v -> Prefs.update { it.copy(locMin = v) }; resched() }
                Text("۰ = خاموش. آدرس و قبله هر چند دقیقه یک‌بار به ساعت فرستاده می‌شود.", style = MaterialTheme.typography.bodySmall)
            }
            Section("پایش سلامت (ضربان و اکسیژن)") {
                SwitchRow("اندازه‌گیری دوره‌ای", st.monitorOn) { v -> Prefs.update { it.copy(monitorOn = v) }; resched() }
                IntervalChips(listOf(15, 30, 60, 120), st.monitorMin, 30) { v -> Prefs.update { it.copy(monitorMin = v) }; resched() }
                Text("روزهای هفته", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ش" to 5, "ی" to 6, "د" to 0, "س" to 1, "چ" to 2, "پ" to 3, "ج" to 4).forEach { (t, b) ->
                        FilterChip(selected = (st.monDays shr b) and 1 == 1, onClick = { Prefs.update { it.copy(monDays = it.monDays xor (1 shl b)) }; resched() }, label = { Text(t) })
                    }
                }
                Text("از ساعت", style = MaterialTheme.typography.labelMedium)
                IntervalChips(listOf(0, 6, 8, 10, 12), st.monFrom, 0, "") { v -> Prefs.update { it.copy(monFrom = v) }; resched() }
                Text("تا ساعت", style = MaterialTheme.typography.labelMedium)
                IntervalChips(listOf(18, 20, 22, 24), st.monTo, 24, "") { v -> Prefs.update { it.copy(monTo = v) }; resched() }
                Text("هر اندازه‌گیری حدود ۵۰ ثانیه طول می‌کشد. ساعت باید به مچ بسته باشد. هرچه فاصله کمتر باشد باتری ساعت بیشتر مصرف می‌شود.", style = MaterialTheme.typography.bodySmall)
            }
            Section("زبان ساعت") {
                Text("ساعت و تاریخ از گوشی به‌صورت خودکار تنظیم می‌شود؛ زبان ساعت هم با همین انتخاب ارسال می‌شود.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "English", 29 to "فارسی", 11 to "العربية", 15 to "Türkçe", 7 to "Русский").forEach { (c, n) ->
                        FilterChip(selected = st.lang == c, onClick = { Prefs.update { it.copy(lang = c) } }, label = { Text(n) })
                    }
                }
            }
            Section("آب‌وهوا (آزمایشی)") {
                Text("⚠ ارسال آب‌وهوا روی چند مورد باعث ریست ساعت شد؛ تا پیدا شدن علت، پیش‌فرض خاموش است.", style = MaterialTheme.typography.bodySmall)
                SwitchRow("ارسال آب‌وهوا به ساعت", st.weatherOn) { v -> Prefs.update { it.copy(weatherOn = v) }; resched() }
                IntervalChips(listOf(30, 60, 120, 180), st.weatherMin, 60) { v -> Prefs.update { it.copy(weatherMin = v) }; resched() }
                Text("دقیقه‌ی ارسال آب‌وهوا (حداقل ۳ دقیقه فاصله با همگام‌سازی و اندازه‌گیری)", style = MaterialTheme.typography.labelMedium)
                IntervalChips(listOf(2, 5, 9, 12, 17, 21, 25, 28, 33, 39, 43, 47, 52, 57).filter { Slots.wxOk(st, it) }, Slots.wxEff(st), 21, "") { v -> Prefs.update { it.copy(wxOff = v) }; resched() }
                Text(if (st.lat != null) "مکان: %.3f, %.3f".format(st.lat, st.lon) else "مکان هنوز مشخص نیست", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { refreshLocation() }) { Text("به‌روزرسانی مکان") }
            }
            Section("آدرس و خیابان روی ساعت") {
                SwitchRow("وقتی ساعت می‌خواهد، آدرس را بفرست", st.addressOn) { v -> Prefs.update { it.copy(addressOn = v) } }
            }
            Section("هدف قدم روزانه") {
                IntervalChips(listOf(5000, 8000, 10000, 12000), st.stepGoal, 8000, "قدم") { v -> Prefs.update { it.copy(stepGoal = v) } }
            }
            Section("شیفت زمانی ساعت") {
                Text("اگر زمان رکوردها در Health Connect چند ساعت جلو/عقب بود، اینجا به ساعت اصلاح کن.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = shiftText,
                    onValueChange = { t ->
                        shiftText = t
                        t.toDoubleOrNull()?.let { d -> Prefs.update { it.copy(shiftHours = d) } }
                    },
                    singleLine = true,
                    label = { Text("ساعت") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }
    }

    @Composable
    private fun ToolsTab() {
        var addr by remember { mutableStateOf("Baku") }
        var raw by remember { mutableStateOf("14") }
        val wcodes = listOf(
            1 to "آفتابی", 2 to "نیمه‌ابری", 4 to "رعدوبرق", 5 to "رعد", 6 to "باران شدید", 7 to "باران متوسط",
            8 to "باران سبک", 9 to "برف سنگین", 10 to "برف متوسط", 11 to "برف", 12 to "مه", 13 to "گردوغبار", 3 to "کد 3"
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Section("ساعت و تاریخ") {
                Button(onClick = { withSvc { it.sendTime() } }) { Text("تنظیم ساعت و تاریخ ساعت از روی گوشی") }
            }
            Section("آب‌وهوا (آزمایشی ⚠)") {
                Text("بین هر دو ارسال حداقل ۹۰ ثانیه فاصله لازم است. اگر ساعت ریست شد، دیگر ادامه نده و به من خبر بده.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { withSvc { it.pushWeather() } }) { Text("ارسال آب‌وهوای فعلی به ساعت") }
                Text("تست آیکن‌ها: یک کد بزن و ببین ساعت چه آیکنی نشان می‌دهد (دمای تست ۲۰ درجه). اگر آیکن‌ها با نام‌ها نخواند، به من بگو.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    wcodes.forEach { (c, n) ->
                        OutlinedButton(onClick = { withSvc { it.pushWeather(c) } }) { Text("$c $n") }
                    }
                }
            }
            Section("آدرس / نام خیابان / قبله") {
                Button(onClick = { withSvc { it.sendAddress() } }) { Text("ارسال موقعیت از روی GPS گوشی") }
                OutlinedTextField(value = addr, onValueChange = { addr = it }, singleLine = true, label = { Text("متن دلخواه (انگلیسی)") })
                OutlinedButton(onClick = { withSvc { it.sendAddress(addr) } }) { Text("ارسال این متن") }
            }
            Section("فرمان خام (پیشرفته)") {
                OutlinedTextField(value = raw, onValueChange = { raw = it }, singleLine = true, label = { Text("hex مثل 14 یا 60 00 01") })
                OutlinedButton(onClick = {
                    val b = Protocol.parseHex(raw)
                    if (b == null) toast("hex نامعتبر") else withSvc { it.sendRaw(b) }
                }) { Text("ارسال") }
            }
            Section("به‌زودی") {
                Text("• مدیریت حافظه و واچ‌فیس‌های ساعت\n• سرعت و مسافت GPS", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    @Composable
    private fun LogTab(ui: UiState) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { copyLog(ui) }) { Text("کپی لاگ") }
                OutlinedButton(onClick = { AppBus.update { it.copy(log = emptyList()) } }) { Text("پاک کردن") }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(ui.log.asReversed()) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}
