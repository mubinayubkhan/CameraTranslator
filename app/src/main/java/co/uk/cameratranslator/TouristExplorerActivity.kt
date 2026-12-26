package co.uk.cameratranslator

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.Geocoder
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.LinearLayout
import android.os.Bundle
import android.widget.TextView
import android.widget.EditText
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.card.MaterialCardView
import com.google.gson.JsonObject
import java.util.concurrent.Executors
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.textFont
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Milestone 1: native map, foreground location, first-open GPS centring,
 * and restoration of the last camera position on subsequent visits.
 */
class TouristExplorerActivity : AppCompatActivity(), LocationListener {
    private lateinit var mapView: MapView
    private lateinit var locationStatus: TextView
    private var map: MapLibreMap? = null
    private var mapStyle: Style? = null
    private var locationManager: LocationManager? = null
    private var latestLocation: Location? = null
    private var locationLayerReady = false
    private var firstLocationFixHandled = false
    private var shouldCentreOnGps = true
    private var locationUpdatesStarted = false
    private val placeRepository = TouristPlaceRepository()
    private val discoveryExecutor = Executors.newSingleThreadExecutor()
    private val photoExecutor = Executors.newFixedThreadPool(4)
    private var photoGalleryOverlay: View? = null
    private var selectedCategory = "All"
    private var searchMode = "location"
    private var discoveredPlaces: List<TouristPlace> = emptyList()
    private var placesLayerReady = false
    private var visibleTypes = mutableSetOf<String>()
    private val selectedDietaryFilters = linkedSetOf<String>()
    private val selectedVenueTypes = linkedSetOf<String>()
    private var placePopup: View? = null
    private var popupPointer: View? = null
    private var selectedPlace: TouristPlace? = null
    private var businessSearchActive = false

    private val preferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(applicationContext)
        setContentView(R.layout.page_tourist_explorer)

        mapView = findViewById(R.id.explorerMapView)
        locationStatus = findViewById(R.id.explorerLocationStatus)
        findViewById<TextView>(R.id.explorerVersionStamp).text = appVersionLabel()
        findViewById<MaterialButton>(R.id.explorerBackButton).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.explorerLocateButton).setOnClickListener { centreOnCurrentLocation() }
        findViewById<MaterialButton>(R.id.explorerZoomInButton).setOnClickListener {
            map?.animateCamera(CameraUpdateFactory.zoomIn())
        }
        findViewById<MaterialButton>(R.id.explorerZoomOutButton).setOnClickListener {
            map?.animateCamera(CameraUpdateFactory.zoomOut())
        }
        findViewById<MaterialButton>(R.id.explorerSearchAreaButton).setOnClickListener { exploreVisibleArea() }
        findViewById<MaterialButton>(R.id.explorerFiltersButton).setOnClickListener { showExplorerFilters() }
        findViewById<MaterialButton>(R.id.explorerClearMapButton).setOnClickListener { clearMapResults() }
        val locationSearch = findViewById<EditText>(R.id.explorerLocationSearchInput)
        val locationSearchButton = findViewById<MaterialButton>(R.id.explorerLocationSearchButton)
        val locationClearButton = findViewById<MaterialButton>(R.id.explorerLocationClearButton)
        locationClearButton.setOnClickListener {
            locationSearch.text?.clear()
            locationSearch.error = null
            locationSearch.requestFocus()
        }
        locationSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                locationClearButton.visibility =
                    if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        locationClearButton.visibility =
            if (locationSearch.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        val searchModeGroup = findViewById<com.google.android.material.chip.ChipGroup>(R.id.explorerSearchModeGroup)
        searchModeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            searchMode = if (checkedIds.contains(R.id.explorerSearchBusiness)) "business" else "location"
            locationSearch.hint = if (searchMode == "business")
                "Business or place, optionally add a city"
            else "Search a city, postcode or address"
            locationSearch.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        locationSearchButton.setOnClickListener { performSearch() }
        locationSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else false
        }
        findViewById<com.google.android.material.chip.ChipGroup>(R.id.explorerCategoryGroup)
            .setOnCheckedStateChangeListener { _, checkedIds ->
                selectedCategory = when (checkedIds.firstOrNull()) {
                    R.id.categoryAttractions -> "Attractions"
                    R.id.categoryNature -> "Nature"
                    R.id.categoryFood -> "Food & drink"
                    R.id.categoryCulture -> "Culture"
                    R.id.categoryHalal -> "Halal food"
                    R.id.categoryMosques -> "Mosques"
                    else -> "All"
                }
                // Food subcategory and dietary filters remain available across
                // All searches too; do not silently discard them on category changes.
            }

        findViewById<com.google.android.material.chip.ChipGroup>(R.id.explorerVisibilityGroup)
            .setOnCheckedStateChangeListener { group, _ ->
                val selected = group.checkedChipIds.mapNotNull { id ->
                    group.findViewById<com.google.android.material.chip.Chip>(id)
                        ?.takeIf { it.isCheckable }?.text?.toString()
                }.toSet()
                visibleTypes.clear()
                visibleTypes.addAll(selected)
                if (discoveredPlaces.isNotEmpty()) updatePlacesSource()
            }

        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mapLibreMap ->
            map = mapLibreMap
            mapLibreMap.uiSettings.isCompassEnabled = true
            mapLibreMap.uiSettings.isRotateGesturesEnabled = true
            mapLibreMap.uiSettings.isTiltGesturesEnabled = false

            // Set a sensible camera immediately, before the first styled frame is shown.
            mapLibreMap.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(IBERIA_LATITUDE, IBERIA_LONGITUDE))
                        .zoom(IBERIA_ZOOM)
                        .build()
                )
            )
            mapLibreMap.setStyle(Style.Builder().fromUri(MAP_STYLE_URL)) { style ->
                mapStyle = style
                addLocationLayerIfPossible()
                addPlacesLayerIfPossible()
                restoreCameraOrPrepareGps()
                mapLibreMap.addOnCameraIdleListener {
                    if (mapView.visibility == android.view.View.VISIBLE) {
                        saveCameraPosition(mapLibreMap.cameraPosition)
                        positionPlacePopup()
                    }
                }
                mapView.visibility = android.view.View.VISIBLE
                mapLibreMap.addOnMapClickListener { point ->
                    val screenPoint = mapLibreMap.projection.toScreenLocation(point)
                    val clusterHits = mapLibreMap.queryRenderedFeatures(
                        screenPoint, PLACES_CLUSTER_CIRCLE_LAYER_ID
                    )
                    if (clusterHits.isNotEmpty()) {
                        mapLibreMap.animateCamera(
                            CameraUpdateFactory.newLatLngZoom(
                                point, (mapLibreMap.cameraPosition.zoom + 2.2).coerceAtMost(18.0)
                            ), 350
                        )
                    } else showPlaceAt(point)
                    true
                }
                checkLocationPermissionAndStart()
            }
        }
    }


    private fun showExplorerFilters() {
        if (discoveredPlaces.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Map filters")
                .setMessage("Explore this area first. Available map categories will appear here.")
                .setPositiveButton("Got it", null)
                .show()
            return
        }

        val categoryOptions = discoveredPlaces.map { displayGroup(it) }.distinct().sorted()
        val venueOptions = discoveredPlaces.mapNotNull { it.venueType }.distinct().sorted()
        val dietaryOptions = buildList {
            if (discoveredPlaces.any { it.halalStatus != null }) add("Halal")
            if (discoveredPlaces.any { it.vegetarianStatus in setOf("yes", "only") || it.veganStatus in setOf("yes", "only") }) add("Vegetarian")
            if (discoveredPlaces.any { it.veganStatus in setOf("yes", "only") }) add("Vegan")
        }
        val stagedVisibleTypes = visibleTypes.toMutableSet()
        val stagedVenueTypes = selectedVenueTypes.toMutableSet()
        val stagedDietaryFilters = selectedDietaryFilters.toMutableSet()
        val checkboxViews = linkedMapOf<String, com.google.android.material.checkbox.MaterialCheckBox>()

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(8))
        }
        fun addSectionHeading(label: String) {
            panel.addView(TextView(this).apply {
                text = label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(232, 199, 123))
                setPadding(0, dp(10), 0, dp(5))
            })
        }
        fun addFilterCheckbox(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
            val checkbox = com.google.android.material.checkbox.MaterialCheckBox(this).apply {
                text = label
                isChecked = checked
                setTextColor(Color.rgb(245, 242, 232))
                buttonTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Color.rgb(232, 199, 123), Color.rgb(190, 198, 190))
                )
                setOnCheckedChangeListener { _, isChecked -> onChanged(isChecked) }
            }
            checkboxViews[label] = checkbox
            panel.addView(checkbox)
        }

        addSectionHeading("MAP CATEGORIES")
        categoryOptions.forEach { category ->
            addFilterCheckbox(category, category in stagedVisibleTypes) { checked ->
                if (checked) stagedVisibleTypes.add(category) else stagedVisibleTypes.remove(category)
            }
        }
        if (venueOptions.isNotEmpty()) {
            addSectionHeading("FOOD & DRINK TYPES")
            venueOptions.forEach { venueType ->
                addFilterCheckbox(venueType, venueType in stagedVenueTypes) { checked ->
                    if (checked) stagedVenueTypes.add(venueType)
                    else stagedVenueTypes.remove(venueType)
                }
            }
        }
        if (dietaryOptions.isNotEmpty()) {
            addSectionHeading("DIETARY PREFERENCES")
            dietaryOptions.forEach { preference ->
                addFilterCheckbox(preference, preference in stagedDietaryFilters) { checked ->
                    if (checked) stagedDietaryFilters.add(preference)
                    else stagedDietaryFilters.remove(preference)
                }
            }
        }

        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            addView(panel)
        }
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        fun actionButton(label: String, emphasized: Boolean = false, action: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (emphasized) Color.rgb(9, 48, 37) else Color.rgb(232, 199, 123))
                setPadding(dp(10), dp(11), dp(10), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    if (emphasized) {
                        setColor(Color.rgb(232, 199, 123))
                    } else {
                        setColor(Color.rgb(31, 75, 60))
                        setStroke(dp(1), Color.rgb(117, 145, 112))
                    }
                }
                setOnClickListener { action() }
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(TextView(this).apply {
                text = "Map filters"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(247, 243, 228))
                setPadding(dp(24), dp(18), dp(24), dp(8))
            })
            .setView(dialogContent)
            .create()

        actions.addView(actionButton("SHOW ALL") {
            stagedVisibleTypes.clear()
            stagedVisibleTypes.addAll(categoryOptions)
            stagedVenueTypes.clear()
            stagedDietaryFilters.clear()
            checkboxViews.forEach { (label, checkbox) ->
                checkbox.isChecked = label in stagedVisibleTypes ||
                    label in stagedVenueTypes || label in stagedDietaryFilters
            }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
        actions.addView(actionButton("CLEAR ALL") {
            stagedVisibleTypes.clear()
            stagedVenueTypes.clear()
            stagedDietaryFilters.clear()
            checkboxViews.values.forEach { it.isChecked = false }
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(5); marginEnd = dp(5) })
        actions.addView(actionButton("CANCEL") {
            dialog.dismiss()
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(5); marginEnd = dp(5) })
        actions.addView(actionButton("APPLY", true) {
            visibleTypes.clear()
            visibleTypes.addAll(stagedVisibleTypes)
            selectedVenueTypes.clear()
            selectedVenueTypes.addAll(stagedVenueTypes)
            selectedDietaryFilters.clear()
            selectedDietaryFilters.addAll(stagedDietaryFilters)
            updateFilterSummary()
            updatePlacesSource()
            dialog.dismiss()
        }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(5) })
        dialogContent.addView(actions)

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                setColor(Color.rgb(8, 48, 37))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(214, 181, 109))
            })
        }
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels - dp(44)).coerceAtMost(dp(420)),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT
        )
    }

    private fun updateFilterSummary() {
        val summary = findViewById<TextView>(R.id.explorerActiveFilters)
        val button = findViewById<MaterialButton>(R.id.explorerFiltersButton)
        val activeCategoryCount = visibleTypes.size
        val count = selectedDietaryFilters.size + selectedVenueTypes.size + activeCategoryCount
        button.text = if (count > 0) "☷  Filters" else "☷  Filters"
        val activeLabels = selectedVenueTypes.toList() + selectedDietaryFilters.toList()
        summary.text = if (activeLabels.isNotEmpty())
            activeLabels.joinToString(" • ")
        else if (discoveredPlaces.isNotEmpty() && visibleTypes.isEmpty())
            "No map categories selected"
        else "Explore by category"
    }

    private fun exploreVisibleArea() {
        val currentMap = map ?: return
        val bounds = currentMap.projection.visibleRegion.latLngBounds
        val south = bounds.latitudeSouth
        val north = bounds.latitudeNorth
        val west = bounds.longitudeWest
        val east = bounds.longitudeEast
        if (north - south > 0.18 || east - west > 0.18) {
            locationStatus.text = "Zoom in closer to explore a smaller area"
            return
        }
        locationStatus.text = "Finding places in this area…"
        val button = findViewById<MaterialButton>(R.id.explorerSearchAreaButton)
        button.isEnabled = false
        discoveryExecutor.execute {
            val result = placeRepository.search(south, west, north, east, selectedCategory)
            runOnUiThread {
                button.isEnabled = true
                result.onSuccess { places ->
                    discoveredPlaces = places
                    rebuildVisibilityFilters()
                    updatePlacesSource()
                    if (places.isEmpty()) {
                        locationStatus.text = "No named places found here • try another area"
                    }
                }.onFailure {
                    locationStatus.text = "Place search unavailable • please try again"
                    AlertDialog.Builder(this)
                        .setTitle("Place search diagnostic")
                        .setMessage(it.localizedMessage ?: "Unknown place service error")
                        .setPositiveButton("Close", null)
                        .show()
                }
            }
        }
    }

    private fun addPlacesLayerIfPossible() {
        val style = mapStyle ?: return
        if (placesLayerReady) return
        try {
            // Use the supplied transparent WebP artwork as native MapLibre marker images.
            val markerImages = listOf(
                "tourist-attraction" to R.drawable.tourist_attraction,
                "tourist-nature" to R.drawable.tourist_nature,
                "tourist-food" to R.drawable.tourist_food,
                "tourist-cafe" to R.drawable.tourist_cafe,
                "tourist-bakery" to R.drawable.tourist_bakery,
                "tourist-ice-cream" to R.drawable.tourist_ice_cream,
                "tourist-fast-food" to R.drawable.tourist_fast_food,
                "tourist-street-food" to R.drawable.tourist_street_food,
                "tourist-vegetarian-vegan" to R.drawable.tourist_vegetarian_vegan,
                "tourist-pubs-bars" to R.drawable.tourist_pubs_bars,
                "tourist-culture" to R.drawable.tourist_culture,
                "tourist-halal" to R.drawable.tourist_halal,
                "tourist-mosque" to R.drawable.tourist_mosque
            )
            markerImages.forEach { (imageId, resourceId) ->
                val bitmap = BitmapFactory.decodeResource(resources, resourceId)
                    ?: throw IllegalStateException("Could not load map marker $imageId")
                style.addImage(imageId, bitmap)
            }
            val clusteredSource = GeoJsonSource(
                PLACES_SOURCE_ID,
                FeatureCollection.fromFeatures(emptyArray()),
                GeoJsonOptions().withCluster(true).withClusterRadius(58).withClusterMaxZoom(14)
            )
            style.addSource(clusteredSource)
            style.addLayer(CircleLayer(PLACES_CLUSTER_CIRCLE_LAYER_ID, PLACES_SOURCE_ID)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    circleRadius(22f), circleColor("#075640"),
                    circleStrokeColor("#D6B56D"), circleStrokeWidth(2.5f)
                ))
            style.addLayer(SymbolLayer(PLACES_LAYER_ID, PLACES_SOURCE_ID)
                .withFilter(Expression.not(Expression.has("point_count")))
                .withProperties(
                    iconImage("{marker_icon}"), iconSize(0.42f), iconAnchor("bottom"),
                    iconAllowOverlap(true), iconIgnorePlacement(true)
                ))
            // Keep the count label above every marker layer so the number stays visible.
            style.addLayer(SymbolLayer(PLACES_CLUSTER_COUNT_LAYER_ID, PLACES_SOURCE_ID)
                .withFilter(Expression.has("point_count"))
                .withProperties(
                    textField("{point_count}"),
                    // OpenFreeMap Liberty serves Noto Sans glyphs, not MapLibre's default Open Sans stack.
                    textFont(arrayOf("Noto Sans Regular")),
                    textColor("#FFF5D8"),
                    textSize(14f),
                    textHaloColor("#075640"),
                    textHaloWidth(1.5f),
                    textAllowOverlap(true)
                ))
            placesLayerReady = true
        } catch (error: Exception) {
            locationStatus.text = "Map ready • place markers unavailable"
        }
    }

    private fun performSearch() {
        if (searchMode == "business") searchForBusiness() else searchForLocation()
    }

    private fun searchForBusiness() {
        val input = findViewById<EditText>(R.id.explorerLocationSearchInput)
        val button = findViewById<MaterialButton>(R.id.explorerLocationSearchButton)
        val query = input.text.toString().trim()
        if (query.length < 2) {
            input.error = "Enter a business or place name"
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        button.isEnabled = false
        locationStatus.text = "Searching Portugal & Spain for $query…"
        discoveryExecutor.execute {
            val result = try {
                val connection = (URL(TouristPlaceRepository.WORKER_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 12000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                try {
                    connection.outputStream.use {
                        it.write(JSONObject().put("action", "business_search").put("query", query)
                            .toString().toByteArray(Charsets.UTF_8))
                    }
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (status !in 200..299) throw IllegalStateException("Business search failed (HTTP $status)")
                    val array = JSONObject(body).optJSONArray("results") ?: org.json.JSONArray()
                    val places = ArrayList<TouristPlace>()
                    val queryParts = query.split(",", limit = 2)
                    val nameQuery = queryParts[0].trim()
                    val locationQuery = queryParts.getOrNull(1)?.trim().orEmpty()
                    val queryWords = nameQuery.lowercase(Locale.ROOT)
                        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
                    val locationWords = locationQuery.lowercase(Locale.ROOT)
                        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val lat = item.optString("lat").toDoubleOrNull() ?: continue
                        val lon = item.optString("lon").toDoubleOrNull() ?: continue
                        val extra = item.optJSONObject("extratags") ?: JSONObject()
                        val named = item.optJSONObject("namedetails") ?: JSONObject()
                        val address = item.optString("display_name")
                        val name = named.optString("name").takeIf { it.isNotBlank() }
                            ?: address.substringBefore(",").ifBlank { query }
                        val kind = item.optString("type").replace('_', ' ').replaceFirstChar { it.uppercase() }
                        val searchableName = name.lowercase(Locale.ROOT)
                        val searchableAddress = address.lowercase(Locale.ROOT)
                        if (queryWords.isNotEmpty() && !queryWords.all { searchableName.contains(it) }) continue
                        if (locationWords.isNotEmpty() && !locationWords.all { searchableAddress.contains(it) }) continue
                        if (kind.lowercase(Locale.ROOT) in setOf("residential", "administrative", "suburb", "neighbourhood")) continue
                        places.add(TouristPlace(
                            id = "search/${item.optString("osm_type")}/${item.optLong("osm_id")}",
                            name = name,
                            category = kind.ifBlank { "Place" },
                            latitude = lat, longitude = lon, description = "",
                            address = address,
                            phone = extra.optString("phone").takeIf { it.isNotBlank() },
                            website = extra.optString("website").takeIf { it.startsWith("http", true) },
                            halalStatus = null, vegetarianStatus = null, veganStatus = null,
                            cuisine = extra.optString("cuisine").takeIf { it.isNotBlank() },
                            venueType = null
                        ))
                    }
                    places
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                runOnUiThread {
                    button.isEnabled = true
                    locationStatus.text = "Business search unavailable"
                    Toast.makeText(this, e.localizedMessage ?: "Please try again", Toast.LENGTH_LONG).show()
                }
                emptyList()
            }
            runOnUiThread {
                button.isEnabled = true
                if (result.isEmpty()) {
                    locationStatus.text = "No matching businesses or places found"
                    return@runOnUiThread
                }
                showBusinessSearchResults(result)
            }
        }
    }

    private fun showBusinessSearchResults(results: List<TouristPlace>) {
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), dp(8)) }
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setCustomTitle(TextView(this).apply {
                text = "SEARCH RESULTS  (${results.size})"
                textSize = 17f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(232, 199, 123)); setPadding(dp(22), dp(18), dp(22), dp(8))
            }).setView(scroll).setNegativeButton("CANCEL", null).create()
        results.forEach { place ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(12), dp(13), dp(12))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(24, 68, 53)); cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.rgb(117, 145, 112))
                }
                isClickable = true; isFocusable = true
                setOnClickListener {
                    businessSearchActive = true
                    discoveredPlaces = listOf(place)
                    visibleTypes.clear(); visibleTypes.add(displayGroup(place))
                    selectedVenueTypes.clear(); selectedDietaryFilters.clear()
                    updatePlacesSource()
                    map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(place.latitude, place.longitude), 16.5))
                    locationStatus.text = "Showing \${place.name} • Clear to restore map"
                    mapView.postDelayed({
                        if (businessSearchActive && !isFinishing && !isDestroyed) showPlacePopup(place)
                    }, 450)
                    dialog.dismiss()
                }
            }
            item.addView(TextView(this).apply {
                text = place.name; textSize = 16f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(247, 243, 228))
            })
            item.addView(TextView(this).apply {
                text = place.category; textSize = 11f; setTextColor(Color.rgb(232, 199, 123))
                setPadding(0, dp(4), 0, dp(3))
            })
            item.addView(TextView(this).apply {
                text = place.address; textSize = 12f; setTextColor(Color.rgb(210, 220, 211))
            })
            content.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
                setColor(Color.rgb(8, 48, 37)); cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(214, 181, 109))
            })
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Color.rgb(232, 199, 123))
        }
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels - dp(44)).coerceAtMost(dp(440)),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT)
    }

    private fun clearMapResults() {
        businessSearchActive = false
        discoveredPlaces = emptyList()
        visibleTypes.clear(); selectedVenueTypes.clear(); selectedDietaryFilters.clear()
        findViewById<com.google.android.material.chip.ChipGroup>(R.id.explorerVisibilityGroup).removeAllViews()
        dismissPlacePopup()
        (mapStyle?.getSource(PLACES_SOURCE_ID) as? GeoJsonSource)
            ?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        updateFilterSummary()
        locationStatus.text = "Map cleared • move the map, then explore this area"
        Toast.makeText(this, "Map results cleared", Toast.LENGTH_SHORT).show()
    }

    private fun searchForLocation() {
        val input = findViewById<EditText>(R.id.explorerLocationSearchInput)
        val button = findViewById<MaterialButton>(R.id.explorerLocationSearchButton)
        val query = input.text.toString().trim()
        if (query.isBlank()) {
            input.error = "Enter a town, city or place"
            return
        }
        // Dismiss the keyboard for both the search button and keyboard Search action.
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        button.isEnabled = false
        locationStatus.text = "Finding $query…"
        discoveryExecutor.execute {
            val result = try {
                if (!Geocoder.isPresent()) emptyList()
                else Geocoder(this, Locale.getDefault()).getFromLocationName(query, 1).orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
            runOnUiThread {
                button.isEnabled = true
                val destination = result.firstOrNull()
                if (destination == null) {
                    locationStatus.text = "Couldn't find that location • try adding the country"
                    Toast.makeText(this, "Location not found. Try a more specific search.", Toast.LENGTH_LONG).show()
                } else {
                    val target = LatLng(destination.latitude, destination.longitude)
                    map?.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(target, LOCATION_SEARCH_ZOOM)
                    )
                    val label = destination.featureName
                        ?: destination.locality
                        ?: query
                    locationStatus.text = "Showing $label • tap Explore this area to find places"
                }
            }
        }
    }

    private fun markerIcon(place: TouristPlace): String {
        val name = place.name.lowercase()
        val category = place.category.lowercase()
        val venueType = place.venueType.orEmpty()
        return when {
            category.contains("mosque") || category.contains("islamic") -> "tourist-mosque"
            category.contains("halal") -> "tourist-halal"
            place.vegetarianStatus != null || place.veganStatus != null -> "tourist-vegetarian-vegan"
            venueType == "Cafés" || category.contains("cafe") -> "tourist-cafe"
            venueType == "Bakeries" || category.contains("bakery") -> "tourist-bakery"
            venueType == "Ice Cream Parlours" || category.contains("ice cream") -> "tourist-ice-cream"
            venueType == "Fast Food" || category.contains("fast food") -> "tourist-fast-food"
            venueType == "Street Food" -> "tourist-street-food"
            venueType == "Pubs & Bars" || category.contains("pub") || category.contains("bar") -> "tourist-pubs-bars"
            category.contains("restaurant") || category.contains("food") || venueType == "Restaurants" ||
                venueType == "Food Courts" -> "tourist-food"
            category.contains("beach") || category.contains("park") || category.contains("garden") ||
                category.contains("nature") || category.contains("wood") -> "tourist-nature"
            category.contains("historic") || category.contains("museum") || category.contains("gallery") ||
                category.contains("arts centre") || name.contains("castle") || name.contains("church") ||
                name.contains("cathedral") || name.contains("fort") -> "tourist-culture"
            else -> "tourist-attraction"
        }
    }

    private fun displayGroup(place: TouristPlace): String = when (markerIcon(place)) {
        "tourist-mosque" -> "Mosques"
        "tourist-halal" -> "Halal food"
        "tourist-food", "tourist-cafe", "tourist-bakery", "tourist-ice-cream",
        "tourist-fast-food", "tourist-street-food", "tourist-vegetarian-vegan",
        "tourist-pubs-bars" -> "Food & drink"
        "tourist-nature" -> "Nature"
        "tourist-culture" -> "Culture"
        "tourist-attraction" -> "Attractions"
        "tourist-beach" -> "Beaches"
        "tourist-park" -> "Parks"
        "tourist-historic" -> "Historic sites"
        "tourist-museum" -> "Museums"
        else -> "Attractions"
    }

    private fun rebuildVisibilityFilters() {
        val group = findViewById<com.google.android.material.chip.ChipGroup>(R.id.explorerVisibilityGroup)
        val types = discoveredPlaces.map { displayGroup(it) }.distinct().sorted()
        // A new search replaces the previous result set, so reset visibility to
        // every category returned by this search instead of carrying stale
        // selections from the previous category/search into the new map.
        visibleTypes.clear()
        visibleTypes.addAll(types)
        group.removeAllViews()
        fun actionChip(label: String, action: () -> Unit) {
            group.addView(com.google.android.material.chip.Chip(this).apply {
                text = label; isCheckable = false; isClickable = true
                setOnClickListener { action() }
            })
        }
        actionChip("Show all") {
            visibleTypes.clear(); visibleTypes.addAll(types)
            for (i in 0 until group.childCount) {
                val chip = group.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
                if (chip.isCheckable) chip.isChecked = true
            }
            updatePlacesSource()
        }
        actionChip("Hide all") {
            visibleTypes.clear()
            for (i in 0 until group.childCount) {
                val chip = group.getChildAt(i) as? com.google.android.material.chip.Chip ?: continue
                if (chip.isCheckable) chip.isChecked = false
            }
            updatePlacesSource()
        }
        types.forEach { type ->
            group.addView(com.google.android.material.chip.Chip(this).apply {
                text = type; isCheckable = true; isChecked = type in visibleTypes
                isClickable = true
            })
        }
    }

    private fun matchesVenueTypeFilters(place: TouristPlace): Boolean {
        if (selectedVenueTypes.isEmpty()) return true
        return place.venueType in selectedVenueTypes
    }

    private fun matchesDietaryFilters(place: TouristPlace): Boolean {
        if (selectedDietaryFilters.isEmpty()) return true
        return selectedDietaryFilters.any { filter ->
            when (filter) {
                "Halal" -> place.halalStatus != null
                "Vegetarian" -> place.vegetarianStatus in setOf("yes", "only") ||
                    place.veganStatus in setOf("yes", "only")
                "Vegan" -> place.veganStatus in setOf("yes", "only")
                else -> true
            }
        }
    }

    private fun updatePlacesSource() {
        if (!placesLayerReady) addPlacesLayerIfPossible()
        val features = discoveredPlaces.filter { place ->
            displayGroup(place) in visibleTypes && matchesVenueTypeFilters(place) && matchesDietaryFilters(place)
        }.map { place ->
            val properties = JsonObject().apply {
                addProperty("place_id", place.id)
                addProperty("name", place.name)
                addProperty("category", place.category)
                addProperty("description", place.description)
                addProperty("marker_icon", markerIcon(place))
            }
            Feature.fromGeometry(Point.fromLngLat(place.longitude, place.latitude), properties)
        }
        (mapStyle?.getSource(PLACES_SOURCE_ID) as? GeoJsonSource)
            ?.setGeoJson(FeatureCollection.fromFeatures(features))
        dismissPlacePopup()
        updateFilterSummary()
        locationStatus.text = "${features.size} of ${discoveredPlaces.size} places shown • adjust filters below"
    }

    private fun showPlaceAt(location: LatLng) {
        val currentMap = map ?: return
        val screenPoint = currentMap.projection.toScreenLocation(location)

        // Markers are bottom-anchored, so their visible artwork sits above the
        // geographic coordinate. Use a generous rectangular touch target that
        // covers the full icon rather than a small circle around its tip.
        val hitWidth = dp(66).toFloat()
        val hitHeight = dp(72).toFloat()
        val hitBelowAnchor = dp(12).toFloat()
        val nearest = discoveredPlaces
            .filter { displayGroup(it) in visibleTypes && matchesDietaryFilters(it) }
            .mapNotNull { place ->
                val markerPoint = currentMap.projection.toScreenLocation(
                    LatLng(place.latitude, place.longitude)
                )
                val dx = kotlin.math.abs(markerPoint.x - screenPoint.x)
                val dy = screenPoint.y - markerPoint.y
                if (dx <= hitWidth / 2f && dy >= -hitHeight && dy <= hitBelowAnchor) {
                    // Prefer the marker whose anchor is closest, while allowing
                    // taps anywhere across the visible marker artwork.
                    val score = (dx / (hitWidth / 2f)) * (dx / (hitWidth / 2f)) +
                        ((dy + hitHeight / 2f) / (hitHeight / 2f)) *
                        ((dy + hitHeight / 2f) / (hitHeight / 2f))
                    place to score
                } else null
            }
            .minByOrNull { it.second }?.first

        if (nearest != null) showPlacePopup(nearest) else dismissPlacePopup()
    }

    private fun showPlacePopup(place: TouristPlace) {
        dismissPlacePopup()
        selectedPlace = place
        val root = findViewById<FrameLayout>(android.R.id.content)
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            setCardBackgroundColor(Color.rgb(12, 55, 43))
            strokeColor = Color.rgb(214, 181, 109)
            strokeWidth = dp(1)
            cardElevation = dp(12).toFloat()
            isClickable = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(12))
        }
        content.addView(TextView(this).apply {
            text = place.name; setTextColor(Color.rgb(247, 243, 228))
            textSize = 17f; typeface = Typeface.DEFAULT_BOLD; maxLines = 2
        })
        content.addView(TextView(this).apply {
            text = place.category; setTextColor(Color.rgb(214, 181, 109))
            textSize = 12f; setPadding(0, dp(4), 0, dp(7))
        })
        if (place.address.isNotBlank()) {
            content.addView(TextView(this).apply {
                text = place.address; setTextColor(Color.rgb(220, 230, 222))
                textSize = 12f; setPadding(0, dp(4), 0, dp(2)); maxLines = 2
            })
        }
        val placeType = markerIcon(place)
        val isFoodPlace = placeType in setOf(
            "tourist-food", "tourist-halal", "tourist-cafe", "tourist-bakery",
            "tourist-ice-cream", "tourist-fast-food", "tourist-street-food",
            "tourist-vegetarian-vegan", "tourist-pubs-bars"
        )
        if (isFoodPlace) {
            place.cuisine?.let { cuisine ->
                content.addView(TextView(this).apply {
                    text = "Cuisine: " + cuisine.split(';').joinToString(", ") { it.trim().replace('_', ' ') }
                    setTextColor(Color.rgb(220, 230, 222)); textSize = 12f
                    setPadding(0, dp(3), 0, dp(2)); maxLines = 2
                })
            }
            place.halalStatus?.let { status ->
                content.addView(TextView(this).apply {
                    text = if (status == "only") "Halal: Yes • Halal only" else "Halal: Yes"
                    setTextColor(Color.rgb(232, 199, 123)); textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(5), 0, dp(2))
                })
            }
            place.vegetarianStatus?.let { status ->
                content.addView(TextView(this).apply {
                    text = if (status == "only") "Vegetarian: Yes • only" else "Vegetarian: Yes"
                    setTextColor(Color.rgb(220, 230, 222)); textSize = 12f
                    setPadding(0, dp(3), 0, dp(2))
                })
            }
            place.veganStatus?.let { status ->
                content.addView(TextView(this).apply {
                    text = if (status == "only") "Vegan: Yes • only" else "Vegan: Yes"
                    setTextColor(Color.rgb(220, 230, 222)); textSize = 12f
                    setPadding(0, dp(3), 0, dp(2))
                })
            }
        }
        val hasDescriptionCategory = placeType == "tourist-attraction" ||
            placeType == "tourist-nature" || placeType == "tourist-culture"
        if (hasDescriptionCategory && place.description.isNotBlank() &&
            place.description != place.category) {
            content.addView(TextView(this).apply {
                text = place.description; setTextColor(Color.rgb(220, 230, 222))
                textSize = 13f; setPadding(0, dp(6), 0, dp(2)); maxLines = 3
            })
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        fun addPopupAction(label: String, pictogram: String, action: () -> Unit) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(7), dp(5), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(39, 83, 67)); cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.rgb(93, 126, 103))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }
            item.addView(TextView(this).apply {
                text = pictogram
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(232, 199, 123))
                textSize = 21f
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(27)))
            item.addView(TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(245, 242, 232))
                textSize = 9f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(17)))
            actions.addView(item, LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                marginEnd = dp(4); marginStart = dp(4)
            })
        }
        place.phone?.let { phone ->
            addPopupAction("CALL", "☎") {
                try {
                    startActivity(android.content.Intent(android.content.Intent.ACTION_DIAL,
                        android.net.Uri.parse("tel:${android.net.Uri.encode(phone)}")))
                } catch (_: Exception) {
                    Toast.makeText(this@TouristExplorerActivity, "Phone dialler could not be opened", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (!place.website.isNullOrBlank()) {
            addPopupAction("TRUSTPILOT", "★") { showTrustpilot(place) }
        }
        place.website?.let { url ->
            addPopupAction("WEBSITE", "↗") {
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (_: Exception) { Toast.makeText(this@TouristExplorerActivity, "Website could not be opened", Toast.LENGTH_SHORT).show() }
            }
        }
        val showPhotosAction = placeType in setOf(
            "tourist-attraction", "tourist-nature", "tourist-culture"
        )
        if (showPhotosAction) {
            addPopupAction("PHOTOS", "▧") {
                dismissPlacePopup()
                showPlacePhotos(place)
            }
        }
        addPopupAction("NAVIGATE", "➤") {
            val destination = android.net.Uri.parse("google.navigation:q=${place.latitude},${place.longitude}")
            val mapsIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, destination).apply {
                setPackage("com.google.android.apps.maps")
            }
            try {
                if (mapsIntent.resolveActivity(packageManager) != null) startActivity(mapsIntent)
                else startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${place.latitude},${place.longitude}")))
            } catch (_: Exception) {
                Toast.makeText(this@TouristExplorerActivity, "Navigation could not be opened", Toast.LENGTH_SHORT).show()
            }
        }
        content.addView(actions)
        content.addView(TextView(this).apply {
            text = "CLOSE"; gravity = Gravity.END
            setTextColor(Color.rgb(214, 181, 109)); textSize = 11f
            typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(8), 0, 0)
            setOnClickListener { dismissPlacePopup() }
        })
        card.addView(content)
        val pointer = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.rgb(214, 181, 109))
                setStroke(dp(2), Color.rgb(23, 63, 50))
            }
        }
        root.addView(card, FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels - dp(40), dp(310)), FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(pointer, FrameLayout.LayoutParams(dp(16), dp(16)))
        placePopup = card; popupPointer = pointer
        positionPlacePopup()
    }


    private data class CommonsPhoto(
        val title: String,
        val thumbnailUrl: String,
        val pageUrl: String,
        val author: String,
        val licence: String
    )

    private fun showTrustpilot(place: TouristPlace) {
        val website = place.website.orEmpty().trim()
        val domain = try {
            android.net.Uri.parse(
                if (website.startsWith("http", true)) website else "https://$website"
            ).host?.lowercase()?.removePrefix("www.")
        } catch (_: Exception) { null }
        if (domain.isNullOrBlank()) {
            Toast.makeText(this, "This business has no valid website domain", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Checking Trustpilot…", Toast.LENGTH_SHORT).show()
        photoExecutor.execute {
            val details = requestTrustpilot("trustpilot_details", domain)
            runOnUiThread {
                val company = details?.optJSONObject("company")
                if (company == null) {
                    Toast.makeText(this, "No matching Trustpilot profile found", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val companyDomain = company.optString("domain").lowercase().removePrefix("www.")
                if (companyDomain != domain) {
                    Toast.makeText(this, "Trustpilot business match could not be verified", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val rating = company.optDouble("rating", 0.0)
                val count = company.optInt("review_count", 0)
                val message = buildString {
                    append(company.optString("name"))
                    append("\\nTrustScore: ")
                    append(if (rating > 0) String.format(Locale.US, "%.1f / 5", rating) else "Not rated")
                    append("\\nReviews: ")
                    append(count)
                    append("\\n\\nRatings are provided by Trustpilot. Review count and score reflect the returned company profile.")
                }
                AlertDialog.Builder(this)
                    .setTitle("★ Trustpilot")
                    .setMessage(message)
                    .setPositiveButton("VIEW REVIEWS") { _, _ -> loadTrustpilotReviews(domain, company.optString("name")) }
                    .setNegativeButton("CLOSE", null)
                    .show()
            }
        }
    }

    private fun loadTrustpilotReviews(domain: String, companyName: String) {
        Toast.makeText(this, "Loading Trustpilot reviews…", Toast.LENGTH_SHORT).show()
        photoExecutor.execute {
            val result = requestTrustpilot("trustpilot_reviews", domain)
            runOnUiThread {
                val reviews = result?.optJSONArray("reviews")
                if (reviews == null || reviews.length() == 0) {
                    Toast.makeText(this, "No Trustpilot reviews were returned", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val lines = buildString {
                    for (i in 0 until minOf(reviews.length(), 5)) {
                        val review = reviews.optJSONObject(i) ?: continue
                        if (isNotEmpty()) append("\\n\\n——————————\\n\\n")
                        append("★ ".repeat(review.optInt("review_rating", 0).coerceIn(0, 5)))
                        append(review.optString("review_title"))
                        append("\\n")
                        append(review.optString("review_text"))
                        append("\\n")
                        append(review.optString("consumer_name", "Trustpilot user"))
                        append(" • ")
                        append(review.optString("review_time").take(10))
                        if (review.optBoolean("review_is_verified")) append(" • Verified")
                    }
                }
                AlertDialog.Builder(this)
                    .setTitle("$companyName • Trustpilot reviews")
                    .setMessage(lines)
                    .setPositiveButton("CLOSE", null)
                    .show()
            }
        }
    }

    private fun requestTrustpilot(action: String, domain: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            val payload = JSONObject().apply {
                put("action", action)
                put("domain", domain)
                put("locale", "es-ES")
            }
            connection = (URL(TouristPlaceRepository.WORKER_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun showPlacePhotos(place: TouristPlace) {
        if (photoGalleryOverlay != null) return
        val root = findViewById<FrameLayout>(android.R.id.content)
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(5, 22, 18))
            isClickable = true
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(8, 48, 37))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(214, 181, 109))
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(TextView(this).apply {
            text = "PHOTOS"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f
            setTextColor(Color.rgb(232, 199, 123))
        })
        heading.addView(TextView(this).apply {
            text = place.name
            textSize = 18f
            maxLines = 2
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(247, 243, 228))
        })
        header.addView(heading, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(232, 199, 123))
            setPadding(dp(12), dp(5), dp(4), dp(5))
            setOnClickListener { closePlacePhotos() }
        })
        panel.addView(header)
        panel.addView(TextView(this).apply {
            text = "Images from Wikimedia Commons"
            textSize = 12f
            setTextColor(Color.rgb(190, 207, 194))
            setPadding(0, dp(5), 0, dp(12))
        })
        val scroll = ScrollView(this)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(grid)
        panel.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        panel.addView(TextView(this).apply {
            text = "Photo credits and licences are shown with each image."
            textSize = 10f
            setTextColor(Color.rgb(190, 207, 194))
            setPadding(0, dp(10), 0, 0)
        })
        overlay.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { setMargins(dp(12), dp(48), dp(12), dp(24)) })
        root.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        photoGalleryOverlay = overlay

        grid.addView(TextView(this).apply {
            text = "Searching Wikimedia Commons…"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(232, 224, 202))
            setPadding(dp(12), dp(30), dp(12), dp(30))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(120)))

        photoExecutor.execute {
            val result = searchCommonsPhotos(place)
            runOnUiThread {
                if (photoGalleryOverlay !== overlay) return@runOnUiThread
                grid.removeAllViews()
                if (result.isEmpty()) {
                    grid.addView(TextView(this).apply {
                        text = "No matching Commons photos were found for this place. Try again later or browse another attraction."
                        textSize = 14f
                        gravity = Gravity.CENTER
                        setTextColor(Color.rgb(230, 225, 211))
                        setPadding(dp(18), dp(35), dp(18), dp(35))
                    })
                } else {
                    result.chunked(2).forEach { rowPhotos ->
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.TOP
                        }
                        rowPhotos.forEach { photo ->
                            row.addView(createCommonsPhotoCard(photo), LinearLayout.LayoutParams(
                                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                            ).apply {
                                marginEnd = dp(5)
                                marginStart = dp(5)
                                bottomMargin = dp(12)
                            })
                        }
                        if (rowPhotos.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                        grid.addView(row)
                    }
                }
            }
        }
    }

    private fun searchCommonsPhotos(place: TouristPlace): List<CommonsPhoto> {
        // 1) Search category names as well as ordinary file titles. Commons
        // categories often contain the best landmark photos, even when a
        // plain file-name search returns nothing.
        val categoryQueries = linkedSetOf(
            "${place.name} ${place.address}".trim(),
            place.name
        )
        val categoryTitles = linkedSetOf<String>()
        categoryQueries.forEach { query ->
            categoryTitles.addAll(searchCommonsCategories(query))
        }

        val categoryPhotos = mutableListOf<CommonsPhoto>()
        val seenCategoryTitles = linkedSetOf<String>()
        categoryTitles.take(5).forEach { category ->
            if (seenCategoryTitles.add(category)) {
                categoryPhotos.addAll(requestCommonsPhotos(
                    "action=query&format=json&generator=categorymembers" +
                        "&gcmtitle=" + URLEncoder.encode(category, "UTF-8") +
                        "&gcmtype=file&gcmlimit=30" +
                        "&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=640"
                ))
                // Include one level of relevant subcategories, e.g. "Views
                // from Puente Nuevo, Ronda", without crawling the whole tree.
                val subcategories = searchCommonsSubcategories(category)
                subcategories.take(3).forEach { subcategory ->
                    categoryPhotos.addAll(requestCommonsPhotos(
                        "action=query&format=json&generator=categorymembers" +
                            "&gcmtitle=" + URLEncoder.encode(subcategory, "UTF-8") +
                            "&gcmtype=file&gcmlimit=30" +
                            "&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=640"
                    ))
                }
            }
        }
        if (categoryPhotos.isNotEmpty()) return categoryPhotos.distinctBy { it.pageUrl }.take(48)

        // 2) Try the landmark name as a normal file search.
        val byName = requestCommonsPhotos(
            "action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=20" +
                "&gsrsearch=" + URLEncoder.encode(place.name, "UTF-8") +
                "&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=640"
        )
        if (byName.isNotEmpty()) return byName

        // 3) Last resort: nearby geotagged files.
        val coordinate = String.format(Locale.US, "%.6f|%.6f", place.latitude, place.longitude)
        return requestCommonsPhotos(
            "action=query&format=json&generator=geosearch&ggsnamespace=6" +
                "&ggsradius=10000&ggslimit=24&ggscoord=" +
                URLEncoder.encode(coordinate, "UTF-8") +
                "&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=640"
        )
    }

    private fun searchCommonsCategories(query: String): List<String> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val json = requestCommonsJson(
            "action=query&format=json&list=search&srnamespace=14&srlimit=8&srsearch=$encoded"
        ) ?: return emptyList()
        val results = json.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until results.length()).mapNotNull { index ->
            results.optJSONObject(index)?.optString("title")
                ?.takeIf { it.startsWith("Category:") }
        }
    }

    private fun searchCommonsSubcategories(category: String): List<String> {
        val encoded = URLEncoder.encode(category, "UTF-8")
        val json = requestCommonsJson(
            "action=query&format=json&generator=categorymembers" +
                "&gcmtitle=$encoded&gcmtype=subcat&gcmlimit=8"
        ) ?: return emptyList()
        val pages = json.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val keys = pages.keys()
        val titles = mutableListOf<String>()
        while (keys.hasNext()) {
            val title = pages.optJSONObject(keys.next())?.optString("title").orEmpty()
            if (title.startsWith("Category:")) titles.add(title)
        }
        return titles
    }

    private fun requestCommonsJson(query: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("https://commons.wikimedia.org/w/api.php?$query").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 18000
                setRequestProperty(
                    "User-Agent",
                    "CameraTranslator/1.3.9 (Android; https://github.com/mubinayubkhan/CameraTranslator)"
                )
                setRequestProperty("Accept", "application/json")
            }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(body)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun requestCommonsPhotos(query: String): List<CommonsPhoto> {
        val json = requestCommonsJson(query) ?: return emptyList()
        val pages = json.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val photos = mutableListOf<CommonsPhoto>()
        val keys = pages.keys()
        while (keys.hasNext()) {
            val page = pages.optJSONObject(keys.next()) ?: continue
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            val thumb = info.optString("thumburl").ifBlank { info.optString("url") }
            val pageUrl = info.optString("descriptionurl")
            if (thumb.isBlank() || pageUrl.isBlank()) continue
            val metadata = info.optJSONObject("extmetadata")
            val author = metadata?.optJSONObject("Artist")?.optString("value")
                ?.let { cleanCommonsMetadata(it) }.orEmpty().ifBlank { "Author not listed" }
            val licence = metadata?.optJSONObject("LicenseShortName")?.optString("value")
                ?.let { cleanCommonsMetadata(it) }.orEmpty().ifBlank { "Licence details on source page" }
            photos.add(CommonsPhoto(
                title = page.optString("title").removePrefix("File:"),
                thumbnailUrl = thumb,
                pageUrl = pageUrl,
                author = author,
                licence = licence
            ))
        }
        return photos
    }

    private fun cleanCommonsMetadata(value: String): String {
        return value.replace(Regex("<[^>]*>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(180)
    }

    private fun createCommonsPhotoCard(photo: CommonsPhoto): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.rgb(23, 69, 53))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(91, 126, 101))
            }
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                setColor(Color.rgb(35, 78, 64))
                cornerRadius = dp(8).toFloat()
            }
            contentDescription = photo.title
            setOnClickListener { showCommonsPhotoViewer(photo) }
        }
        card.addView(image, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(132)
        ))
        card.addView(TextView(this).apply {
            text = photo.title
            textSize = 11f
            maxLines = 2
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(247, 243, 228))
            setPadding(dp(2), dp(6), dp(2), dp(2))
        })
        card.addView(TextView(this).apply {
            text = "${photo.author} • ${photo.licence}"
            textSize = 9f
            maxLines = 3
            setTextColor(Color.rgb(204, 211, 194))
            setPadding(dp(2), dp(2), dp(2), dp(2))
        })
        card.setOnClickListener { showCommonsPhotoViewer(photo) }
        photoExecutor.execute {
            val bitmap = downloadCommonsThumbnail(photo.thumbnailUrl)
            if (bitmap != null) runOnUiThread {
                if (photoGalleryOverlay != null && image.isAttachedToWindow) image.setImageBitmap(bitmap)
            }
        }
        return card
    }

    private fun downloadCommonsThumbnail(imageUrl: String): Bitmap? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("User-Agent", "CameraTranslator Android app")
            }
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun showCommonsPhotoViewer(photo: CommonsPhoto) {
        val root = findViewById<FrameLayout>(android.R.id.content)
        val viewer = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(3, 15, 12))
            isClickable = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(28), dp(18), dp(24))
        }
        content.addView(TextView(this).apply {
            text = "✕  CLOSE"
            gravity = Gravity.END
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(232, 199, 123))
            setPadding(dp(8), dp(8), dp(8), dp(14))
            setOnClickListener { root.removeView(viewer) }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        content.addView(image, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        content.addView(TextView(this).apply {
            text = "${photo.title}\n${photo.author}\n${photo.licence}"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(232, 224, 202))
            setPadding(0, dp(12), 0, dp(8))
        })
        content.addView(TextView(this).apply {
            text = "VIEW SOURCE & FULL LICENCE  ↗"
            gravity = Gravity.CENTER
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(232, 199, 123))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(photo.pageUrl))) }
                catch (_: Exception) { Toast.makeText(this@TouristExplorerActivity, "Source page could not be opened", Toast.LENGTH_SHORT).show() }
            }
        })
        viewer.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(viewer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        photoExecutor.execute {
            val bitmap = downloadCommonsThumbnail(photo.thumbnailUrl)
            if (bitmap != null) runOnUiThread {
                if (viewer.isAttachedToWindow) image.setImageBitmap(bitmap)
            }
        }
    }

    private fun closePlacePhotos() {
        val root = findViewById<FrameLayout>(android.R.id.content)
        photoGalleryOverlay?.let { root.removeView(it) }
        photoGalleryOverlay = null
    }

    private fun positionPlacePopup() {
        val place = selectedPlace ?: return
        val card = placePopup ?: return
        val pointer = popupPointer ?: return
        val currentMap = map ?: return
        val point = currentMap.projection.toScreenLocation(LatLng(place.latitude, place.longitude))
        val root = findViewById<FrameLayout>(android.R.id.content)
        if (card.width == 0 || card.height == 0) { card.post { positionPlacePopup() }; return }
        val margin = dp(12)
        val screenX = point.x.toInt()
        val screenY = point.y.toInt()
        val x = (screenX - card.width / 2).coerceIn(margin, root.width - card.width - margin)
        val y = (screenY - card.height - dp(30)).coerceIn(dp(70), root.height - card.height - dp(110))
        (card.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = x; topMargin = y; gravity = Gravity.TOP or Gravity.START
        }.also { card.layoutParams = it }
        (pointer.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = (screenX - dp(8)).coerceIn(x + dp(18), x + card.width - dp(26))
            topMargin = (y + card.height - dp(6)).coerceAtMost(root.height - dp(24))
            gravity = Gravity.TOP or Gravity.START
        }.also { pointer.layoutParams = it }
    }

    private fun dismissPlacePopup() {
        val root = findViewById<FrameLayout>(android.R.id.content)
        placePopup?.let { root.removeView(it) }
        popupPointer?.let { root.removeView(it) }
        placePopup = null; popupPointer = null; selectedPlace = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun appVersionLabel(): String {
        val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        return "v${info.versionName ?: "unknown"}"
    }

    private fun restoreCameraOrPrepareGps() {
        val hasSavedCamera = preferences.getBoolean(KEY_HAS_SAVED_CAMERA, false)
        shouldCentreOnGps = !hasSavedCamera
        if (hasSavedCamera) {
            val target = LatLng(
                preferences.getFloat(KEY_LATITUDE, IBERIA_LATITUDE.toFloat()).toDouble(),
                preferences.getFloat(KEY_LONGITUDE, IBERIA_LONGITUDE.toFloat()).toDouble()
            )
            val zoom = preferences.getFloat(KEY_ZOOM, IBERIA_ZOOM.toFloat()).toDouble()
            map?.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder().target(target).zoom(zoom).build()
                )
            )
            locationStatus.text = "Restored your last map view"
        } else {
            map?.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(IBERIA_LATITUDE, IBERIA_LONGITUDE))
                        .zoom(IBERIA_ZOOM)
                        .build()
                )
            )
            locationStatus.text = "Portugal & Spain • finding your location…"
        }
    }

    private fun saveCameraPosition(position: CameraPosition) {
        val target = position.target ?: return
        preferences.edit()
            .putBoolean(KEY_HAS_SAVED_CAMERA, true)
            .putFloat(KEY_LATITUDE, target.latitude.toFloat())
            .putFloat(KEY_LONGITUDE, target.longitude.toFloat())
            .putFloat(KEY_ZOOM, position.zoom.toFloat())
            .apply()
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun checkLocationPermissionAndStart() {
        if (hasLocationPermission()) {
            startLocationUpdates()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ),
                LOCATION_PERMISSION_REQUEST
            )
        }
    }

    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = manager
        try {
            val hasFinePermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val providers = manager.getProviders(true).filter { provider ->
                provider == LocationManager.NETWORK_PROVIDER ||
                    (hasFinePermission && provider == LocationManager.GPS_PROVIDER)
            }
            val lastKnown = providers.mapNotNull { provider ->
                try {
                    @Suppress("MissingPermission")
                    manager.getLastKnownLocation(provider)
                } catch (_: SecurityException) {
                    null
                }
            }.maxByOrNull { it.time }

            if (lastKnown != null && latestLocation == null) onLocationChanged(lastKnown)

            if (providers.isEmpty()) {
                locationStatus.text = "Location services are switched off • browse the map manually"
                return
            }

            if (!locationUpdatesStarted) {
                providers.forEach { provider ->
                    @Suppress("MissingPermission")
                    manager.requestLocationUpdates(
                        provider,
                        LOCATION_UPDATE_INTERVAL_MS,
                        LOCATION_UPDATE_DISTANCE_METRES,
                        this
                    )
                }
                locationUpdatesStarted = true
            }
            if (latestLocation == null) locationStatus.text = "Finding your location…"
        } catch (_: SecurityException) {
            locationStatus.text = "Location permission is needed"
        } catch (_: Exception) {
            locationStatus.text = "Unable to get location • browse the map manually"
        }
    }

    override fun onLocationChanged(location: Location) {
        latestLocation = location
        updateLocationMarker(location)
        if (!firstLocationFixHandled) {
            firstLocationFixHandled = true
            if (shouldCentreOnGps) {
                map?.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(location.latitude, location.longitude),
                        GPS_ZOOM
                    )
                )
            }
        }
        locationStatus.text = if (location.hasAccuracy()) {
            "Your location • ±${location.accuracy.toInt()} m"
        } else {
            "Your location"
        }
    }

    private fun addLocationLayerIfPossible() {
        val style = mapStyle ?: return
        val location = latestLocation ?: return
        if (locationLayerReady) return
        try {
            style.addSource(
                GeoJsonSource(
                    LOCATION_SOURCE_ID,
                    Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))
                )
            )
            style.addLayer(
                CircleLayer(LOCATION_LAYER_ID, LOCATION_SOURCE_ID).withProperties(
                    circleRadius(8f),
                    circleColor("#1677E8"),
                    circleStrokeColor("#FFFFFF"),
                    circleStrokeWidth(3f)
                )
            )
            locationLayerReady = true
        } catch (_: Exception) {
            locationStatus.text = "Map loaded • location marker unavailable"
        }
    }

    private fun updateLocationMarker(location: Location) {
        if (!locationLayerReady) {
            addLocationLayerIfPossible()
            return
        }
        (mapStyle?.getSource(LOCATION_SOURCE_ID) as? GeoJsonSource)?.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))
        )
    }

    private fun centreOnCurrentLocation() {
        val location = latestLocation
        if (location != null) {
            map?.animateCamera(
                CameraUpdateFactory.newLatLngZoom(
                    LatLng(location.latitude, location.longitude),
                    GPS_ZOOM
                )
            )
        } else if (hasLocationPermission()) {
            locationStatus.text = "Waiting for a location fix…"
            startLocationUpdates()
        } else {
            checkLocationPermissionAndStart()
        }
    }

    @Deprecated("Deprecated Android callback retained for API 23 compatibility")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                startLocationUpdates()
            } else {
                locationStatus.text = "Portugal & Spain • location not shared"
                Toast.makeText(
                    this,
                    "You can still browse the map without sharing your location.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mapView.isInitialized) mapView.onResume()
        if (hasLocationPermission() && mapStyle != null) startLocationUpdates()
    }

    override fun onStart() {
        super.onStart()
        if (::mapView.isInitialized) mapView.onStart()
    }

    override fun onPause() {
        stopLocationUpdates()
        if (::mapView.isInitialized) mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        if (::mapView.isInitialized) mapView.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        stopLocationUpdates()
        discoveryExecutor.shutdownNow()
        photoExecutor.shutdownNow()
        if (::mapView.isInitialized) mapView.onDestroy()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::mapView.isInitialized) mapView.onLowMemory()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::mapView.isInitialized) mapView.onSaveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    private fun stopLocationUpdates() {
        try {
            locationManager?.removeUpdates(this)
        } catch (_: SecurityException) {
        } finally {
            locationUpdatesStarted = false
        }
    }

    companion object {
        // OpenFreeMap Liberty: detailed OpenStreetMap-based vector streets and labels.
        private const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
        private const val PREFS_NAME = "tourist_explorer_preferences"
        private const val KEY_HAS_SAVED_CAMERA = "has_saved_camera"
        private const val KEY_LATITUDE = "last_map_latitude"
        private const val KEY_LONGITUDE = "last_map_longitude"
        private const val KEY_ZOOM = "last_map_zoom"
        private const val PLACES_SOURCE_ID = "explorer-tourist-places-source"
        private const val PLACES_LAYER_ID = "explorer-tourist-places-layer"
        private const val PLACES_CLUSTER_CIRCLE_LAYER_ID = "explorer-place-clusters"
        private const val PLACES_CLUSTER_COUNT_LAYER_ID = "explorer-place-cluster-count"
        private const val LOCATION_SOURCE_ID = "explorer-user-location-source"
        private const val LOCATION_LAYER_ID = "explorer-user-location-layer"
        private const val LOCATION_PERMISSION_REQUEST = 7401
        private const val LOCATION_UPDATE_INTERVAL_MS = 5_000L
        private const val LOCATION_UPDATE_DISTANCE_METRES = 10f
        private const val IBERIA_LATITUDE = 39.5
        private const val IBERIA_LONGITUDE = -5.5
        private const val IBERIA_ZOOM = 5.2
        private const val GPS_ZOOM = 14.5
        private const val LOCATION_SEARCH_ZOOM = 13.5
    }
}
