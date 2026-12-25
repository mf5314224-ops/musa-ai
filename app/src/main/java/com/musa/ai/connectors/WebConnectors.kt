package com.musa.ai.connectors

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * وصلات حقيقية بلا مفاتيح: طقس Open-Meteo وويكيبيديا العربية.
 * لا محاكاة: كل رد من خدمة حية، والفشل يرجع سببًا واضحًا.
 */
object WebConnectors {

    sealed interface Query {
        data class Weather(val city: String) : Query
        data class Wikipedia(val topic: String) : Query
    }

    fun parseQuery(text: String): Query? {
        val t = text.trim()
        // سؤال الطقس بصيغ طبيعية: «ما هو الطقس في أسوان»،
        // «إيه الجو في القاهرة النهاردة؟» — مش بس بداية الجملة.
        // قبل الإصلاح كانت الصيغة دي بتعدي للنموذج فيدّعي إنه
        // محلي ومفيش نت بدل ما توصل لوصلة الطقس الحقيقية.
        val weatherIn = Regex("""(?:الطقس|طقس|الجو|جو)\s+في\s+(.+)""")
        weatherIn.find(t)?.let { m ->
            val city = m.groupValues[1].trim()
                .trim('؟', '?', '.', '!', '،')
                .removeSuffix(" النهاردة").removeSuffix(" النهارده")
                .removeSuffix(" اليوم").removeSuffix(" دلوقتي")
                .removeSuffix(" دلوقت").trim()
            if (city.isNotEmpty()) return Query.Weather(city)
        }
        val weatherPrefixes = listOf("الطقس في ", "طقس ", "الجو في ", "جو ")
        for (p in weatherPrefixes) {
            if (t.startsWith(p)) {
                val city = t.removePrefix(p).trim().trim('؟', '?', '.')
                if (city.isNotEmpty()) return Query.Weather(city)
            }
        }
        if (t == "الطقس" || t == "الجو") return Query.Weather("القاهرة")
        val wikiPrefixes = listOf(
            "ابحث في ويكيبيديا عن ", "دور في ويكيبيديا عن ",
            "ويكيبيديا ", "من ويكيبيديا "
        )
        for (p in wikiPrefixes) {
            if (t.startsWith(p)) {
                val topic = t.removePrefix(p).trim().trim('؟', '?', '.')
                if (topic.isNotEmpty()) return Query.Wikipedia(topic)
            }
        }
        return null
    }

    suspend fun answer(query: Query): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            when (query) {
                is Query.Weather -> weather(query.city)
                is Query.Wikipedia -> wikipedia(query.topic)
            }
        }
    }

    private fun getJson(url: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "MusaAI/1.0 (Android)")
        conn.setRequestProperty("Accept", "application/json")
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw IllegalStateException("الخدمة ردت بخطأ $code")
            return JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun weather(city: String): String {
        // «قوص قنا» = city + governorate: try the full name first,
        // then drop trailing words until a place matches.
        val words = city.split(" ").filter { it.isNotBlank() }
        val candidates = (words.size downTo 1).map { words.take(it).joinToString(" ") }
        var place: org.json.JSONObject? = null
        for (candidate in candidates) {
            val q = URLEncoder.encode(candidate, "UTF-8")
            val geo = getJson(
                "https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=ar&format=json"
            )
            val results = geo.optJSONArray("results")
            if (results != null && results.length() > 0) {
                place = results.getJSONObject(0)
                break
            }
        }
        if (place == null) {
            return "ملقيتش مدينة اسمها «$city». جرّب اسم مدينة تانية."
        }
        val lat = place.getDouble("latitude")
        val lon = place.getDouble("longitude")
        val name = place.optString("name", city)
        val country = place.optString("country", "")
        val fc = getJson(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1"
        )
        val current = fc.getJSONObject("current")
        val daily = fc.optJSONObject("daily")
        val temp = current.optDouble("temperature_2m")
        val humidity = current.optInt("relative_humidity_2m")
        val wind = current.optDouble("wind_speed_10m")
        val code = current.optInt("weather_code")
        val max = daily?.optJSONArray("temperature_2m_max")?.optDouble(0)
        val min = daily?.optJSONArray("temperature_2m_min")?.optDouble(0)
        return buildString {
            append("الطقس في $name")
            if (country.isNotEmpty()) append("، $country")
            append(" دلوقتي: ${temp.toInt()}° و${weatherCodeAr(code)}.")
            if (max != null && min != null) {
                append(" النهاردة العظمى ${max.toInt()}° والصغرى ${min.toInt()}°.")
            }
            append(" الرطوبة $humidity% والرياح ${wind.toInt()} كم/ساعة.")
        }
    }

    fun weatherCodeAr(code: Int): String = when (code) {
        0 -> "السماء صافية"
        1, 2 -> "غيوم خفيفة"
        3 -> "غيوم كتير"
        45, 48 -> "ضباب"
        51, 53, 55 -> "رذاذ"
        61, 63, 65 -> "مطر"
        71, 73, 75 -> "تلج"
        80, 81, 82 -> "زخات مطر"
        95, 96, 99 -> "عواصف رعدية"
        else -> "حالة جو متغيرة"
    }

    private fun wikipedia(topic: String): String {
        val q = URLEncoder.encode(topic.replace(' ', '_'), "UTF-8")
        val json = try {
            getJson("https://ar.wikipedia.org/api/rest_v1/page/summary/$q")
        } catch (e: Exception) {
            // بحث بديل لو العنوان مش مطابق
            val search = getJson(
                "https://ar.wikipedia.org/w/api.php?action=query&list=search&format=json" +
                    "&srlimit=1&srsearch=" + URLEncoder.encode(topic, "UTF-8")
            )
            val hits = search.optJSONObject("query")?.optJSONArray("search")
            if (hits == null || hits.length() == 0) {
                return "ملقيتش «$topic» في ويكيبيديا العربية."
            }
            val title = hits.getJSONObject(0).optString("title")
            getJson(
                "https://ar.wikipedia.org/api/rest_v1/page/summary/" +
                    URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            )
        }
        val title = json.optString("title", topic)
        val extract = json.optString("extract", "").trim()
        if (extract.isEmpty()) return "ملقيتش ملخص عن «$topic» في ويكيبيديا العربية."
        return "$title: ${extract.take(900)}"
    }
}
