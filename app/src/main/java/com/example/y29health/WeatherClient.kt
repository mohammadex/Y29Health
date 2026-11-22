package com.example.y29health

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

object WeatherClient {
    fun fetch(lat: Double, lon: Double): WeatherResult {
        val u = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=4"
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 12000
        c.readTimeout = 12000
        val txt = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        val j = JSONObject(txt)
        val cur = j.getJSONObject("current")
        val d = j.getJSONObject("daily")
        val codes = d.getJSONArray("weather_code")
        val mx = d.getJSONArray("temperature_2m_max")
        val mn = d.getJSONArray("temperature_2m_min")
        val days = (0 until codes.length()).map {
            WDay(Protocol.wmoToWatch(codes.getInt(it)), mx.getDouble(it).roundToInt(), mn.getDouble(it).roundToInt())
        }
        return WeatherResult(cur.getDouble("temperature_2m").roundToInt(), Protocol.wmoToWatch(cur.getInt("weather_code")), days)
    }
}

object LocationHelper {
    @SuppressLint("MissingPermission")
    private suspend fun single(lm: LocationManager, ctx: Context, provider: String, timeoutMs: Long): Location? = try {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val cs = CancellationSignal()
                    cont.invokeOnCancellation { cs.cancel() }
                    lm.getCurrentLocation(provider, cs, ContextCompat.getMainExecutor(ctx)) { l -> if (cont.isActive) cont.resume(l) }
                } else {
                    @Suppress("DEPRECATION")
                    lm.requestSingleUpdate(provider, object : LocationListener {
                        override fun onLocationChanged(l: Location) { if (cont.isActive) cont.resume(l) }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
                        override fun onProviderEnabled(p: String) {}
                        override fun onProviderDisabled(p: String) {}
                    }, Looper.getMainLooper())
                }
            }
        }
    } catch (e: Exception) { null }

    /** Recent cached fix if available, else network fix (fast), else GPS fix, else any last known. */
    @SuppressLint("MissingPermission")
    suspend fun fresh(ctx: Context): Pair<Double, Double>? {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val cached = lastKnown(ctx)
        val cachedLoc = try {
            lm.getProviders(true).mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: SecurityException) { null } }
                .filter { System.currentTimeMillis() - it.time < 3 * 60_000 }.maxByOrNull { it.time }
        } catch (e: Exception) { null }
        if (cachedLoc != null) return cachedLoc.latitude to cachedLoc.longitude
        val order = listOf(LocationManager.NETWORK_PROVIDER to 7_000L, LocationManager.GPS_PROVIDER to 15_000L).filter {
            try { lm.isProviderEnabled(it.first) } catch (_: Exception) { false }
        }
        for ((prov, t) in order) {
            val l = single(lm, ctx, prov, t)
            if (l != null) return l.latitude to l.longitude
        }
        return cached
    }

    private fun nominatim(lat: Double, lon: Double): String? {
        return try {
            val u = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&accept-language=en&lat=$lat&lon=$lon"
            val c = URL(u).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", "Y29HealthBridge/0.3")
            c.connectTimeout = 12000
            c.readTimeout = 12000
            val a = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONObject("address") ?: return null
            c.disconnect()
            val road = a.optString("road").ifBlank { a.optString("pedestrian") }.ifBlank { a.optString("suburb") }
            val city = a.optString("city").ifBlank { a.optString("town") }.ifBlank { a.optString("village") }.ifBlank { a.optString("state") }
            listOf(road, city).filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }
        } catch (e: Exception) { null }
    }

    @SuppressLint("MissingPermission")
    fun lastKnown(ctx: Context): Pair<Double, Double>? {
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var best: Location? = null
            for (p in lm.getProviders(true)) {
                val l = try { lm.getLastKnownLocation(p) } catch (_: SecurityException) { null }
                if (l != null && (best == null || l.time > best.time)) best = l
            }
            best?.let { it.latitude to it.longitude }
        } catch (e: Exception) { null }
    }

    @Suppress("DEPRECATION")
    fun street(ctx: Context, lat: Double, lon: Double): String? {
        return try {
            val a = Geocoder(ctx, Locale.ENGLISH).getFromLocation(lat, lon, 1)?.firstOrNull()
            val parts = if (a == null) emptyList() else listOfNotNull(a.thoroughfare, a.subLocality ?: a.locality).distinct()
            if (parts.isNotEmpty()) parts.joinToString(", ") else nominatim(lat, lon)
        } catch (e: Exception) { nominatim(lat, lon) }
    }
}
