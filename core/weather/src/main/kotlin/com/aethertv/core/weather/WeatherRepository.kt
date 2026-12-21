package com.aethertv.core.weather

import android.content.Context
import com.aethertv.core.model.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight, zero-polling Open-Meteo weather client with 6-hour disk cache.
 * Only executes network I/O when explicitly enabled and stale.
 */
class WeatherRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("aether_weather", Context.MODE_PRIVATE)

    fun getCached(): WeatherInfo? {
        val temp = prefs.getInt("temp", Int.MIN_VALUE)
        if (temp == Int.MIN_VALUE) return null
        val cond = prefs.getString("cond", null) ?: return null
        val city = prefs.getString("city", "") ?: ""
        val fetched = prefs.getLong("fetched", 0L)
        return WeatherInfo(temp, cond, city, fetched)
    }

    suspend fun getWeatherIfFreshOrFetch(
        city: String,
        lat: Double,
        lon: Double,
        force: Boolean = false
    ): WeatherInfo? {
        val cached = getCached()
        val now = System.currentTimeMillis()
        if (!force && cached != null && cached.locationName == city && (now - cached.fetchedAtMs) < CACHE_TTL_MS) {
            return cached
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val url = URL(
                    "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current_weather=true"
                )
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3500
                    readTimeout = 3500
                }
                conn.inputStream.bufferedReader().use { reader ->
                    val json = JSONObject(reader.readText())
                    val cw = json.getJSONObject("current_weather")
                    val temp = kotlin.math.round(cw.getDouble("temperature")).toInt()
                    val code = cw.optInt("weathercode", 0)
                    val info = WeatherInfo(
                        temperatureCelsius = temp,
                        conditionLabel = weatherCodeToLabel(code),
                        locationName = city,
                        fetchedAtMs = System.currentTimeMillis()
                    )
                    prefs.edit()
                        .putInt("temp", info.temperatureCelsius)
                        .putString("cond", info.conditionLabel)
                        .putString("city", info.locationName)
                        .putLong("fetched", info.fetchedAtMs)
                        .apply()
                    info
                }
            }.getOrNull() ?: cached
        }
    }

    private fun weatherCodeToLabel(code: Int): String = when (code) {
        0 -> "Clear"
        1, 2 -> "Partly Cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55, 61, 63, 65, 80, 81, 82 -> "Rain"
        71, 73, 75 -> "Snow"
        95, 96, 99 -> "Thunderstorm"
        else -> "Fair"
    }

    companion object {
        private const val CACHE_TTL_MS = 6L * 3600_000L
    }
}
