package co.uk.cameratranslator

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point

class TouristExplorerActivity : AppCompatActivity(), LocationListener {
    private lateinit var mapView: MapView
    private lateinit var locationStatus: TextView
    private var map: MapLibreMap? = null
    private var mapStyle: Style? = null
    private var latestLocation: Location? = null
    private var locationManager: LocationManager? = null
    private var locationLayerReady = false
    private var firstLocationFixHandled = false
    private var shouldCentreOnGps = false

    private val preferences by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        setContentView(R.layout.page_tourist_explorer)
        mapView = findViewById(R.id.explorerMapView)
        locationStatus = findViewById(R.id.explorerLocationStatus)
        @Suppress("DEPRECATION")
        findViewById<TextView>(R.id.explorerVersionStamp).text = "v${packageManager.getPackageInfo(packageName, 0).versionName ?: "unknown"}"
        findViewById<MaterialButton>(R.id.explorerBackButton).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.explorerLocateButton).setOnClickListener { centreOnCurrentLocation() }
        findViewById<MaterialButton>(R.id.explorerZoomInButton).setOnClickListener { map?.animateCamera(CameraUpdateFactory.zoomIn()) }
        findViewById<MaterialButton>(R.id.explorerZoomOutButton).setOnClickListener { map?.animateCamera(CameraUpdateFactory.zoomOut()) }

        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mapLibreMap ->
            map = mapLibreMap
            mapLibreMap.uiSettings.isCompassEnabled = true
            mapLibreMap.uiSettings.isRotateGesturesEnabled = true
            mapLibreMap.uiSettings.isTiltGesturesEnabled = false
            mapLibreMap.addOnCameraIdleListener {
                val position = mapLibreMap.cameraPosition
                val target = position.target ?: return@addOnCameraIdleListener
                preferences.edit()
                    .putBoolean(KEY_HAS_SAVED_CAMERA, true)
                    .putFloat(KEY_LATITUDE, target.latitude.toFloat())
                    .putFloat(KEY_LONGITUDE, target.longitude.toFloat())
                    .putFloat(KEY_ZOOM, position.zoom.toFloat())
                    .apply()
            }
            mapLibreMap.setStyle(Style.Builder().fromUri(MAP_STYLE_URL)) { style ->
                mapStyle = style
                addLocationLayerIfPossible()
                restoreCameraOrShowIberia()
                checkLocationPermissionAndStart()
            }
        }
    }

    private fun restoreCameraOrShowIberia() {
        val hasSavedCamera = preferences.getBoolean(KEY_HAS_SAVED_CAMERA, false)
        shouldCentreOnGps = !hasSavedCamera
        val target = if (hasSavedCamera) {
            LatLng(
                preferences.getFloat(KEY_LATITUDE, IBERIA_LATITUDE.toFloat()).toDouble(),
                preferences.getFloat(KEY_LONGITUDE, IBERIA_LONGITUDE.toFloat()).toDouble()
            )
        } else LatLng(IBERIA_LATITUDE, IBERIA_LONGITUDE)
        val zoom = if (hasSavedCamera) preferences.getFloat(KEY_ZOOM, IBERIA_ZOOM.toFloat()).toDouble() else IBERIA_ZOOM
        map?.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(target).zoom(zoom).build()))
        locationStatus.text = if (hasSavedCamera) "Restored your last map view" else "Portugal & Spain"
    }

    private fun checkLocationPermissionAndStart() {
        if (hasLocationPermission()) startLocationUpdates()
        else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), LOCATION_PERMISSION_REQUEST)
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = manager
        try {
            val providers = manager.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
            val lastKnown = providers.mapNotNull { provider -> manager.getLastKnownLocation(provider) }.maxByOrNull { it.time }
            if (lastKnown != null) onLocationChanged(lastKnown)
            if (providers.isEmpty()) {
                locationStatus.text = "Location services are switched off"
                return
            }
            providers.forEach { provider -> manager.requestLocationUpdates(provider, LOCATION_UPDATE_INTERVAL_MS, LOCATION_UPDATE_DISTANCE_METRES, this) }
            if (latestLocation == null) locationStatus.text = "Finding your location…"
        } catch (_: SecurityException) {
            locationStatus.text = "Location permission is needed"
        } catch (_: Exception) {
            locationStatus.text = "Unable to get location"
        }
    }

    override fun onLocationChanged(location: Location) {
        latestLocation = location
        updateLocationMarker(location)
        if (!firstLocationFixHandled) {
            firstLocationFixHandled = true
            if (shouldCentreOnGps) {
                map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), GPS_ZOOM))
            }
        }
        locationStatus.text = "Your location • " + if (location.hasAccuracy()) "±${location.accuracy.toInt()} m" else "GPS"
    }

    private fun addLocationLayerIfPossible() {
        val style = mapStyle ?: return
        if (locationLayerReady) return
        val location = latestLocation ?: return
        try {
            style.addSource(GeoJsonSource(LOCATION_SOURCE_ID, Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))))
            style.addLayer(CircleLayer(LOCATION_LAYER_ID, LOCATION_SOURCE_ID).withProperties(
                circleRadius(8f), circleColor("#1677E8"), circleStrokeColor("#FFFFFF"), circleStrokeWidth(3f)
            ))
            locationLayerReady = true
        } catch (_: Exception) {
            locationStatus.text = "Map loaded; location marker unavailable"
        }
    }

    private fun updateLocationMarker(location: Location) {
        val style = mapStyle ?: return
        if (!locationLayerReady) {
            addLocationLayerIfPossible()
            return
        }
        (style.getSource(LOCATION_SOURCE_ID) as? GeoJsonSource)?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude)))
    }

    private fun centreOnCurrentLocation() {
        val location = latestLocation
        if (location != null) map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), GPS_ZOOM))
        else if (hasLocationPermission()) {
            locationStatus.text = "Waiting for a location fix…"
            startLocationUpdates()
        } else checkLocationPermissionAndStart()
    }

    @Deprecated("Deprecated in Android API; retained for compatibility with permission callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) startLocationUpdates()
            else {
                locationStatus.text = "Showing Portugal & Spain • location not shared"
                Toast.makeText(this, "You can browse the map without sharing your location.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mapView.isInitialized) mapView.onResume()
        if (hasLocationPermission() && mapStyle != null) startLocationUpdates()
    }
    override fun onStart() { super.onStart(); if (::mapView.isInitialized) mapView.onStart() }
    override fun onPause() { stopLocationUpdates(); if (::mapView.isInitialized) mapView.onPause(); super.onPause() }
    override fun onStop() { if (::mapView.isInitialized) mapView.onStop(); super.onStop() }
    override fun onDestroy() { stopLocationUpdates(); if (::mapView.isInitialized) mapView.onDestroy(); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); if (::mapView.isInitialized) mapView.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) { if (::mapView.isInitialized) mapView.onSaveInstanceState(outState); super.onSaveInstanceState(outState) }

    private fun stopLocationUpdates() {
        try { locationManager?.removeUpdates(this) } catch (_: SecurityException) {}
    }

    companion object {
        private const val MAP_STYLE_URL = "https://demotiles.maplibre.org/style.json"
        private const val PREFS_NAME = "tourist_explorer_preferences"
        private const val KEY_HAS_SAVED_CAMERA = "has_saved_camera"
        private const val KEY_LATITUDE = "last_map_latitude"
        private const val KEY_LONGITUDE = "last_map_longitude"
        private const val KEY_ZOOM = "last_map_zoom"
        private const val LOCATION_SOURCE_ID = "explorer-user-location-source"
        private const val LOCATION_LAYER_ID = "explorer-user-location-layer"
        private const val LOCATION_PERMISSION_REQUEST = 7401
        private const val LOCATION_UPDATE_INTERVAL_MS = 5000L
        private const val LOCATION_UPDATE_DISTANCE_METRES = 10f
        private const val IBERIA_LATITUDE = 39.5
        private const val IBERIA_LONGITUDE = -5.5
        private const val IBERIA_ZOOM = 5.2
        private const val GPS_ZOOM = 14.5
    }
}
