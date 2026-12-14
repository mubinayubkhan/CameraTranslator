package co.uk.cameratranslator

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class TouristPlace(
    val id: String,
    val name: String,
    val category: String,
    val latitude: Double,
    val longitude: Double,
    val description: String,
    val website: String?
)

/**
 * Small-area OpenStreetMap discovery client. Public Overpass servers are best-effort;
 * callers should cache results and avoid repeated automatic requests.
 */
class TouristPlaceRepository {
    private val endpoints = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter"
    )

    fun search(
        south: Double, west: Double, north: Double, east: Double,
        category: String
    ): Result<List<TouristPlace>> {
        val bbox = "$south,$west,$north,$east"
        val selectors = when (category) {
            "Attractions" -> """nwr["tourism"~"attraction|museum|gallery|zoo|theme_park|viewpoint|aquarium|artwork"]($bbox);nwr["historic"]($bbox);"""
            "Nature" -> """nwr["leisure"~"park|garden|nature_reserve|beach_resort"]($bbox);nwr["natural"~"beach|cave|peak|waterfall"]($bbox);"""
            "Food & drink" -> """nwr["amenity"~"restaurant|cafe|bar|pub|food_court"]($bbox);"""
            "Culture" -> """nwr["historic"]($bbox);nwr["tourism"~"museum|gallery|artwork"]($bbox);"""
            else -> """nwr["tourism"~"attraction|museum|gallery|zoo|theme_park|viewpoint|aquarium|artwork"]($bbox);nwr["historic"]($bbox);nwr["leisure"~"park|garden|nature_reserve|beach_resort"]($bbox);nwr["natural"~"beach|cave|peak|waterfall"]($bbox);nwr["amenity"~"restaurant|cafe|bar|pub"]($bbox);"""
        }
        val query = """[out:json][timeout:15][maxsize:134217728];($selectors);out center;"""
        var lastError: Exception? = null
        for (endpoint in endpoints) {
            try {
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 12_000
                    readTimeout = 18_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    setRequestProperty("User-Agent", "CameraTranslator-TouristExplorer/1.3")
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    val body = "data=" + URLEncoder.encode(query, "UTF-8")
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        throw IllegalStateException("Place service HTTP $code: ${responseBody.take(180)}")
                    }
                    if (!responseBody.trimStart().startsWith("{")) {
                        val detail = responseBody.replace(Regex("<[^>]*>"), " ")
                            .replace(Regex("\\s+"), " ").trim().take(180)
                        throw IllegalStateException(
                            if (detail.isBlank()) "Place service returned an unexpected response"
                            else "Place service returned an error: $detail"
                        )
                    }
                    return Result.success(parse(responseBody))
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        return Result.failure(lastError ?: IllegalStateException("Place search unavailable"))
    }

    private fun parse(raw: String): List<TouristPlace> {
        val response = JSONObject(raw)
        response.optString("remark").takeIf { it.isNotBlank() }?.let {
            throw IllegalStateException("Place search could not complete: ${it.take(160)}")
        }
        val elements = response.optJSONArray("elements") ?: return emptyList()
        val results = ArrayList<TouristPlace>()
        for (i in 0 until elements.length()) {
            val item = elements.optJSONObject(i) ?: continue
            val tags = item.optJSONObject("tags") ?: continue
            val name = tags.optString("name").trim()
            if (name.isBlank()) continue
            val center = item.optJSONObject("center")
            val lat = if (item.has("lat")) item.optDouble("lat", Double.NaN) else center?.optDouble("lat", Double.NaN) ?: Double.NaN
            val lon = if (item.has("lon")) item.optDouble("lon", Double.NaN) else center?.optDouble("lon", Double.NaN) ?: Double.NaN
            if (!lat.isFinite() || !lon.isFinite()) continue
            val category = when {
                tags.has("historic") -> "Historic site"
                tags.has("tourism") -> tags.optString("tourism").replace('_', ' ').replaceFirstChar { it.uppercase() }
                tags.has("leisure") -> tags.optString("leisure").replace('_', ' ').replaceFirstChar { it.uppercase() }
                tags.has("natural") -> tags.optString("natural").replace('_', ' ').replaceFirstChar { it.uppercase() }
                else -> tags.optString("amenity").replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
            val description = listOf("description", "short_description", "addr:street")
                .firstNotNullOfOrNull { key -> tags.optString(key).takeIf { it.isNotBlank() } }
                ?: category
            results.add(
                TouristPlace(
                    id = "${item.optString("type")}/${item.optLong("id")}",
                    name = name,
                    category = category,
                    latitude = lat,
                    longitude = lon,
                    description = description,
                    website = tags.optString("website").takeIf { it.startsWith("http") }
                )
            )
        }
        return results.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }
}
