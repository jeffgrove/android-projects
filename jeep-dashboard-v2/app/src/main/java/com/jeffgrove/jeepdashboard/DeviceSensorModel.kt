package com.jeffgrove.jeepdashboard

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import kotlin.math.abs
import kotlin.math.exp

data class MotionReading(
    val acceleration: SensorVector? = null,
    val gravity: SensorVector? = null,
    val gyro: SensorVector? = null,
    val gravitySource: String = "Waiting for data",
    val rawGravity: SensorVector? = null
)

data class GpsFix(
    val latitude: Double,
    val longitude: Double,
    val horizontalAccuracyM: Float?,
    val altitudeM: Double?,
    val verticalAccuracyM: Float?,
    val speedMps: Float?,
    val bearingDegrees: Float?,
    val elapsedNanos: Long
)

class DeviceSensorModel(private val app: Application) : AndroidViewModel(app), SensorEventListener {
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val locations = app.getSystemService(LocationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val gyroscope = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val accelerometerInfo = sensorInfo(accelerometer, "m/s²")
    val gravityInfo = sensorInfo(gravitySensor, "m/s²")
    val gyroscopeInfo = sensorInfo(gyroscope, "rad/s")
    val gpsAdvertised = app.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)
    val gpsProviderPresent: Boolean
        get() = locations?.hasProvider(LocationManager.GPS_PROVIDER) == true

    private val tripMetrics = TripMetrics()
    var trip by mutableStateOf(TripSnapshot())
        private set

    fun startTrip() {
        tripMetrics.start(SystemClock.elapsedRealtimeNanos())
        updateTrip()
    }

    fun endTrip() {
        tripMetrics.end(SystemClock.elapsedRealtimeNanos())
        updateTrip()
    }

    fun resetTrip() {
        tripMetrics.reset()
        updateTrip()
    }

    private fun updateTrip() {
        val snapshot = tripMetrics.snapshot(SystemClock.elapsedRealtimeNanos())
        if (snapshot != trip) trip = snapshot
    }

    var motion by mutableStateOf(MotionReading())
        private set
    var calibration by mutableStateOf<MountFrame?>(null)
        private set
    var calibrationNotice by mutableStateOf("")
        private set

    var precisePermission by mutableStateOf(false)
        private set
    var gpsStatus by mutableStateOf("Not started")
        private set
    var fix by mutableStateOf<GpsFix?>(null)
        private set
    var fixAgeSeconds by mutableStateOf<Long?>(null)
        private set
    var satellites by mutableStateOf<Int?>(null)
        private set
    var usedSatellites by mutableStateOf<Int?>(null)
        private set
    var gnssStatus by mutableStateOf("Not started")
        private set

    private var active = false
    private var gpsRunning = false
    private var gnssRegistered = false
    private var gpsStartNanos = 0L
    private var currentAcceleration: SensorVector? = null
    private var filteredAcceleration: SensorVector? = null
    private var currentGravity: SensorVector? = null
    private var currentGyro: SensorVector? = null
    private var accelTime = 0L
    private var gravityTime = 0L
    private var gyroTime = 0L
    private var accelRegistered = false
    private var gravityRegistered = false

    private fun sensorInfo(sensor: Sensor?, unit: String): String =
        if (sensor == null) "Not available"
        else "${sensor.name} · resolution ${sensor.resolution} $unit"

    private val ticker = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.elapsedRealtimeNanos()
            val acceleration = currentAcceleration?.takeIf { now - accelTime < 1_000_000_000L }
            val rawGravity = currentGravity?.takeIf { now - gravityTime < 1_000_000_000L }
            val filtered = filteredAcceleration?.takeIf { acceleration != null }
            val usableAndroidGravity = InclinationMath.usableGravity(rawGravity)
            val chosenGravity = InclinationMath.preferredGravity(rawGravity, filtered)
            val gyro = currentGyro?.takeIf { now - gyroTime < 1_000_000_000L }
            motion = MotionReading(
                acceleration = acceleration,
                gravity = chosenGravity,
                gyro = gyro,
                gravitySource = when {
                    usableAndroidGravity != null -> "Android gravity sensor"
                    chosenGravity != null && rawGravity != null ->
                        "Low-pass filtered accelerometer (0.5 s) — Android gravity invalid"
                    chosenGravity != null -> "Low-pass filtered accelerometer (0.5 s)"
                    rawGravity != null || filtered != null -> "No valid gravity vector"
                    accelRegistered || gravityRegistered -> "Waiting for motion sensor data"
                    else -> "No usable inclination sensor"
                },
                rawGravity = rawGravity
            )
            fixAgeSeconds = fix?.let { ((now - it.elapsedNanos) / 1_000_000_000L).coerceAtLeast(0L) }
            if (gpsRunning && fixAgeSeconds != null && fixAgeSeconds!! > 5L) {
                gpsStatus = "Last GPS fix is stale"
            }
            updateTrip()
            handler.postDelayed(this, 100L)
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            // GPS_PROVIDER only; never substitute cached/network location.
            if (!active || !gpsRunning || location.provider != LocationManager.GPS_PROVIDER ||
                location.elapsedRealtimeNanos < gpsStartNanos) return
            fix = GpsFix(
                location.latitude, location.longitude,
                location.accuracy.takeIf { location.hasAccuracy() },
                location.altitude.takeIf { location.hasAltitude() },
                location.verticalAccuracyMeters.takeIf { location.hasVerticalAccuracy() },
                location.speed.takeIf { location.hasSpeed() },
                location.bearing.takeIf { location.hasBearing() },
                location.elapsedRealtimeNanos
            )
            fix?.let { current ->
                tripMetrics.accept(TripSample(
                    current.elapsedNanos, current.speedMps?.toDouble(),
                    current.horizontalAccuracyM?.toDouble(), current.altitudeM,
                    current.verticalAccuracyM?.toDouble()
                ))
                updateTrip()
            }
            fixAgeSeconds = 0
            gpsStatus = "GPS fix received"
        }

        override fun onProviderEnabled(provider: String) {
            if (active && gpsRunning && provider == LocationManager.GPS_PROVIDER) {
                gpsStatus = "Waiting for a satellite fix"
                gnssStatus = if (gnssRegistered) "Waiting for satellite status" else "GNSS status unavailable"
            }
        }

        override fun onProviderDisabled(provider: String) {
            if (active && provider == LocationManager.GPS_PROVIDER) {
                tripMetrics.breakSegment()
                fix = null
                fixAgeSeconds = null
                satellites = null
                usedSatellites = null
                gnssStatus = "GPS provider disabled"
                gpsStatus = "GPS is disabled; enable Location in Android settings"
            }
        }
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            if (!active || !gnssRegistered) return
            satellites = status.satelliteCount
            usedSatellites = (0 until status.satelliteCount).count { status.usedInFix(it) }
            gnssStatus = "Satellite status received"
        }
    }

    fun start() {
        if (active) return
        active = true
        accelRegistered = register(accelerometer)
        gravityRegistered = register(gravitySensor)
        register(gyroscope)
        refreshGps()
        handler.post(ticker)
    }

    private fun register(sensor: Sensor?): Boolean =
        sensor != null && runCatching {
            sensors?.registerListener(this, sensor, 20_000, handler) == true
        }.getOrDefault(false)

    override fun onSensorChanged(event: SensorEvent) {
        if (!active || event.values.size < 3) return
        val v = SensorVector(
            event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble()
        )
        if (!v.x.isFinite() || !v.y.isFinite() || !v.z.isFinite()) return
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val dt = (event.timestamp - accelTime) / 1e9
                val previous = filteredAcceleration
                filteredAcceleration = if (previous == null || dt <= 0 || dt > 1.0) v
                    else {
                        val alpha = 1.0 - exp(-dt / 0.5)
                        previous * (1.0 - alpha) + v * alpha
                    }
                currentAcceleration = v
                accelTime = event.timestamp
            }
            Sensor.TYPE_GRAVITY -> {
                currentGravity = v
                gravityTime = event.timestamp
            }
            Sensor.TYPE_GYROSCOPE -> {
                currentGyro = v
                gyroTime = event.timestamp
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun zeroInclination() {
        val g = motion.gravity
        val acceleration = motion.acceleration
        if (g == null) {
            calibrationNotice = "No current gravity reading."
            return
        }
        if ((acceleration != null && abs(acceleration.length() - 9.80665) > 0.6) ||
            (motion.gyro?.length() ?: 0.0) > 0.1) {
            calibrationNotice = "Hold the device still, then zero again."
            return
        }
        val frame = InclinationMath.calibrate(g)
        if (frame == null) {
            calibrationNotice = "Hold the screen upright or at its mounting angle, not flat."
            return
        }
        calibration = frame
        calibrationNotice = "Mounting reference captured."
    }

    fun clearCalibration() {
        calibration = null
        calibrationNotice = ""
    }

    @SuppressLint("MissingPermission")
    fun refreshGps() {
        precisePermission = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!active) return
        stopGps()
        fix = null
        fixAgeSeconds = null
        satellites = null
        usedSatellites = null
        gnssStatus = "Not started"

        val manager = locations
        if (manager == null || !gpsProviderPresent) {
            gpsStatus = "No GPS provider on this device"
            return
        }
        if (!precisePermission) {
            gpsStatus = "Precise location permission required"
            return
        }

        try {
            gpsStatus = if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                "Waiting for a satellite fix"
            } else {
                "GPS is disabled; enable Location in Android settings"
            }
            gpsStartNanos = SystemClock.elapsedRealtimeNanos()
            // Keep the listener registered even if GPS is currently disabled,
            // so enabling the provider can resume this foreground test.
            gpsRunning = true
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, app.mainExecutor, locationListener
            )
        } catch (e: Exception) {
            stopGps()
            gpsStatus = "GPS error: ${e.message ?: e.javaClass.simpleName}"
            return
        }

        try {
            gnssRegistered = manager.registerGnssStatusCallback(app.mainExecutor, gnssCallback)
            gnssStatus = if (gnssRegistered) "Waiting for satellite status" else "GNSS status unavailable"
        } catch (e: Exception) {
            gnssStatus = "Satellite status unavailable: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun stopGps() {
        tripMetrics.breakSegment()
        if (gpsRunning) {
            gpsRunning = false
            runCatching { locations?.removeUpdates(locationListener) }
        }
        if (gnssRegistered) {
            gnssRegistered = false
            runCatching { locations?.unregisterGnssStatusCallback(gnssCallback) }
        }
    }

    fun stop() {
        if (!active) return
        active = false
        handler.removeCallbacksAndMessages(null)
        sensors?.unregisterListener(this)
        stopGps()
        currentAcceleration = null
        filteredAcceleration = null
        currentGravity = null
        currentGyro = null
        accelTime = 0
        gravityTime = 0
        gyroTime = 0
        motion = MotionReading()
        fix = null
        fixAgeSeconds = null
        satellites = null
        usedSatellites = null
        gpsStatus = "Stopped"
        gnssStatus = "Stopped"
        // Keep the temporary mounting calibration across configuration changes.
    }

    override fun onCleared() {
        stop()
        super.onCleared()
    }
}
