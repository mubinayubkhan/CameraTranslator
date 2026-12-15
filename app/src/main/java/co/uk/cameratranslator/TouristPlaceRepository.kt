package co.uk.cameratranslator

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class TouristPlace(
    val id: String,
    val name: String,
    val category: String,
    val latitude: Double,
    val longitude: Double,
    val description: String,
    val address: String,
    val phone: String?,
    val website: String?,
    val halalStatus: String?,
    val vegetarianStatus: String?,
    val veganStatus: String?,
    val cuisine: String?,
    val venueType: String?
)

/** Routes place discovery through our secure Cloudflare Worker. */
class TouristPlaceRepository {
    fun search(
        south: Double, west: Double, north: Double, east: Double,
        category: String
    ): Result<List<TouristPlace>> {
        var connection: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                put("bbox", JSONArray().put(south).put(west).put(north).put(east))
                put("category", category)
            }
            connection = (URL(WORKER_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 35_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val response = try {
                JSONObject(responseBody)
            } catch (_: Exception) {
                throw IllegalStateException(
                    if (responseBody.isBlank()) "Place service returned an empty response"
                    else "Place service returned an unexpected response: ${responseBody.take(500)}"
                )
            }

            if (status !in 200..299) {
                val message = response.optString("message").takeIf { it.isNotBlank() }
                    ?: response.optString("error").takeIf { it.isNotBlank() }
                    ?: "HTTP $status"
                throw IllegalStateException("Place search failed: $message")
            }

            response.optString("error").takeIf { it.isNotBlank() }?.let { error ->
                val detail = response.optString("message")
                throw IllegalStateException(
                    if (detail.isNotBlank()) "Place search failed: $detail"
                    else "Place search failed: $error"
                )
            }

            Result.success(parse(response))
        } catch (e: Exception) {
            Result.failure(
                if (e is java.net.SocketTimeoutException)
                    IllegalStateException("Place search timed out. Please try again.")
                else e
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun parse(response: JSONObject): List<TouristPlace> {
        val elements = response.optJSONArray("elements") ?: return emptyList()
        val results = ArrayList<TouristPlace>()
        for (i in 0 until elements.length()) {
            val item = elements.optJSONObject(i) ?: continue
            val tags = item.optJSONObject("tags") ?: continue
            val name = tags.optString("name").trim()
            if (name.isBlank()) continue

            val center = item.optJSONObject("center")
            val lat = if (item.has("lat")) item.optDouble("lat", Double.NaN)
                else center?.optDouble("lat", Double.NaN) ?: Double.NaN
            val lon = if (item.has("lon")) item.optDouble("lon", Double.NaN)
                else center?.optDouble("lon", Double.NaN) ?: Double.NaN
            if (!lat.isFinite() || !lon.isFinite()) continue

            val amenity = tags.optString("amenity").trim().lowercase()
            val shop = tags.optString("shop").trim().lowercase()
            val cuisineTag = tags.optString("cuisine").trim().lowercase()
            val venueType = when {
                shop == "street_food" || cuisineTag.split(';').any { it.trim() == "street_food" } -> "Street Food"
                amenity == "restaurant" -> "Restaurants"
                amenity == "cafe" -> "Cafés"
                amenity == "pub" || amenity == "bar" -> "Pubs & Bars"
                amenity == "fast_food" -> "Fast Food"
                amenity == "food_court" -> "Food Courts"
                shop == "bakery" -> "Bakeries"
                amenity == "ice_cream" || shop == "ice_cream" -> "Ice Cream Parlours"
                else -> null
            }
            val halalStatus = tags.optString("diet:halal").trim().lowercase()
                .takeIf { it == "yes" || it == "only" }
            val isMosque = tags.optString("religion").equals("muslim", true) ||
                tags.optString("building").equals("mosque", true) ||
                (tags.optString("amenity") == "place_of_worship" &&
                    tags.optString("religion").equals("muslim", true))
            val category = when {
                isMosque -> "Mosque"
                halalStatus != null -> "Halal food"
                tags.has("historic") -> "Historic site"
                tags.has("tourism") -> tags.optString("tourism").replace('_', ' ')
                    .replaceFirstChar { it.uppercase() }
                tags.has("leisure") -> tags.optString("leisure").replace('_', ' ')
                    .replaceFirstChar { it.uppercase() }
                tags.has("natural") -> tags.optString("natural").replace('_', ' ')
                    .replaceFirstChar { it.uppercase() }
                else -> tags.optString("amenity").replace('_', ' ')
                    .replaceFirstChar { it.uppercase() }
            }
            val description = listOf("description", "short_description")
                .firstNotNullOfOrNull { key -> tags.optString(key).trim().takeIf { it.isNotBlank() } }
                .orEmpty()
            val street = listOf("addr:housenumber", "addr:street")
                .map { tags.optString(it).trim() }.filter { it.isNotBlank() }.joinToString(" ")
            val locality = listOf("addr:city", "addr:postcode")
                .map { tags.optString(it).trim() }.filter { it.isNotBlank() }.joinToString(", ")
            val address = listOf(street, locality).filter { it.isNotBlank() }.joinToString(", ")
            val phone = listOf("contact:phone", "phone")
                .firstNotNullOfOrNull { key -> tags.optString(key).trim().takeIf { it.isNotBlank() } }

            results.add(
                TouristPlace(
                    id = "${item.optString("type")}/${item.optLong("id")}",
                    name = name,
                    category = category,
                    latitude = lat,
                    longitude = lon,
                    description = description,
                    address = address,
                    phone = phone,
                    website = tags.optString("website").trim().takeIf { it.startsWith("http") },
                    halalStatus = halalStatus,
                    vegetarianStatus = tags.optString("diet:vegetarian").trim().lowercase()
                        .takeIf { it in setOf("yes", "only") },
                    veganStatus = tags.optString("diet:vegan").trim().lowercase()
                        .takeIf { it in setOf("yes", "only") },
                    cuisine = tags.optString("cuisine").trim().takeIf { it.isNotBlank() },
                    venueType = venueType
                )
            )
        }
        return results.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    companion object {
        private const val WORKER_URL =
            "https://camera-translator-tourist-api.mubin-ayub-khan.workers.dev"
    }
}
