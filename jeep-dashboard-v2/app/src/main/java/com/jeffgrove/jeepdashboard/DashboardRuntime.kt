package com.jeffgrove.jeepdashboard

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.time.Instant

/** Process-wide model shared by the activity and its active-trip foreground service.
 * All state and trip accounting are updated on the main thread. Only the OBD
 * socket worker performs blocking adapter I/O. */
class DashboardRuntime private constructor(private val app: Application) {
    companion object {
        private var instance: DashboardRuntime? = null
        fun get(app: Application): DashboardRuntime = instance ?: DashboardRuntime(app).also { instance = it }
    }

    val vehicle = BluetoothDashboardModel(app)
    val sensors = DeviceSensorModel(app)
    private val metrics = TripMetrics()
    private val fuelMetrics = FuelTripMetrics()
    private val gpsMotion = GpsMotionFilter()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("trip_checkpoint", 0)
    private val settingsPrefs = app.getSharedPreferences("dashboard_settings", 0)
    var inclineConfig by mutableStateOf(loadInclineConfig())
        private set
    var fuelTankCapacityGal by mutableStateOf(settingsPrefs.getString("fuel_tank_capacity_gal", null)
        ?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 })
        private set

    fun saveFuelTankCapacity(value: String): Boolean {
        val input = value.trim()
        val capacity = input.toDoubleOrNull()
        if (input.isNotEmpty() && (capacity == null || !capacity.isFinite() || capacity <= 0.0)) return false
        val editor = settingsPrefs.edit()
        if (capacity == null) editor.remove("fuel_tank_capacity_gal")
        else editor.putString("fuel_tank_capacity_gal", capacity.toString())
        editor.apply()
        fuelTankCapacityGal = capacity
        return true
    }
    // Only completed (or interrupted/closed) recordings can be shared.
    var activeLogFile by mutableStateOf<File?>(null)
        private set

    fun savedRecordings(): List<File> = TripLogFiles.recordings(tripLogDirectories(app), activeLogFile)

    private var visible = false
    private var writer: BufferedWriter? = null
    private var lastCheckpointMs = 0L
    var trip by mutableStateOf(loadCheckpoint())
        private set
    private var tripStartedElapsedMs = Long.MAX_VALUE
    var gaugeExtrema by mutableStateOf(loadGaugeExtrema())
        private set
    var calculatedExtrema by mutableStateOf(loadCalculatedExtrema())
        private set
    var fuelTrip by mutableStateOf(loadFuelTrip())
        private set

    init {
        // Retire v2.14's optional SD backup permission and configuration.
        // Do not touch any files on the card or in the primary trip directory.
        settingsPrefs.getString("backup_folder", null)?.let { storedUri ->
            runCatching {
                app.contentResolver.releasePersistableUriPermission(Uri.parse(storedUri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        if (settingsPrefs.contains("backup_folder") || settingsPrefs.contains("backup_enabled")) {
            settingsPrefs.edit().remove("backup_folder").remove("backup_enabled").apply()
        }
        vehicle.readingListener = ::recordGaugeReading
        sensors.locationFixListener = { fix ->
            if (fix == null) metrics.clearElevationHistory()
            else metrics.observeElevationFix(fix.elapsedNanos / 1_000_000L,
                SystemClock.elapsedRealtime(), fix.altitudeM, fix.verticalAccuracyM?.toDouble())
        }
    }

    private fun loadInclineConfig(): InclinationConfig {
        val defaults = InclinationConfig()
        fun setting(key: String, fallback: Double) =
            settingsPrefs.getString(key, null)?.toDoubleOrNull() ?: fallback
        val saved = InclinationConfig(
            setting("pitch_down_warning", defaults.pitchDownWarning),
            setting("pitch_down_critical", defaults.pitchDownCritical),
            setting("pitch_up_warning", defaults.pitchUpWarning),
            setting("pitch_up_critical", defaults.pitchUpCritical),
            setting("roll_warning", defaults.rollWarning),
            setting("roll_critical", defaults.rollCritical)
        )
        return saved.takeIf { it.valid() } ?: defaults
    }

    fun saveInclineConfig(config: InclinationConfig): Boolean {
        if (!config.valid()) return false
        settingsPrefs.edit()
            .putString("pitch_down_warning", config.pitchDownWarning.toString())
            .putString("pitch_down_critical", config.pitchDownCritical.toString())
            .putString("pitch_up_warning", config.pitchUpWarning.toString())
            .putString("pitch_up_critical", config.pitchUpCritical.toString())
            .putString("roll_warning", config.rollWarning.toString())
            .putString("roll_critical", config.rollCritical.toString())
            .apply()
        inclineConfig = config
        return true
    }

    private fun recordGaugeReading(field: LiveField, reading: Reading) {
        if (!trip.running || !reading.valid || reading.measuredAtMs < tripStartedElapsedMs) return
        if (field == LiveField.SPEED) metrics.observeSpeed(reading.numeric?.times(0.44704))
        val rpm = vehicle.readings[LiveField.RPM].freshNumber(reading.measuredAtMs, 3500L)
        val old = gaugeExtrema[field]
        val next = accumulateGaugeExtrema(field, old, reading.numeric, rpm)
        if (next != null && next != old) gaugeExtrema = gaugeExtrema + (field to next)
        if (isEngineRunningRpm(rpm) && field in listOf(LiveField.ACTUAL_TORQUE, LiveField.REFERENCE_TORQUE, LiveField.RPM)) {
            fun live(f: LiveField) = vehicle.readings[f].freshNumber(reading.measuredAtMs, f.freshnessMs)
            val torque = calculatedEngineTorque(live(LiveField.ACTUAL_TORQUE), live(LiveField.REFERENCE_TORQUE))
            val values = mapOf(CalculatedPerformance.TORQUE to torque,
                CalculatedPerformance.HORSEPOWER to calculatedHorsepower(torque, rpm))
            for ((metric, value) in values) {
                val previous = calculatedExtrema[metric]
                val range = extendGaugeExtrema(previous, value)
                if (range != null && range != previous) calculatedExtrema = calculatedExtrema + (metric to range)
            }
        }
    }
    var startingTrip by mutableStateOf(false)
        private set
    var tripNotice by mutableStateOf("")
        private set

    private val ticker = object : Runnable {
        override fun run() {
            if (!trip.running) return
            sample(write = true)
            handler.postDelayed(this, 1000L)
        }
    }

    fun enterActivity() {
        visible = true
        vehicle.enterForeground()
        sensors.start()
    }

    fun leaveActivity(changingConfigurations: Boolean) {
        visible = false
        if (!changingConfigurations) releaseIfIdle()
    }

    private fun releaseIfIdle() {
        if (!visible && !trip.running && !startingTrip) {
            vehicle.leaveForeground()
            sensors.stop()
        }
    }

    fun serviceTypes(): Int {
        var types = 0
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true)
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        return types
    }

    fun refreshServiceTypes() {
        if (visible && trip.running) {
            runCatching { app.startForegroundService(Intent(app, TripRecordingService::class.java)) }
                .onFailure { tripNotice = "Could Not Refresh Trip Service: ${it.message}" }
        }
    }

    fun startTrip() {
        if (trip.running || startingTrip) return
        if (serviceTypes() == 0) {
            tripNotice = "Enable Precise Location or Bluetooth Access in OBD Connection or Sensors Before Starting a Trip."
            return
        }
        startingTrip = true
        tripNotice = ""
        try {
            app.startForegroundService(Intent(app, TripRecordingService::class.java))
        } catch (e: Exception) {
            failStart("Could Not Start Trip: ${e.message}")
        }
    }

    internal fun failStart(message: String) {
        startingTrip = false
        tripNotice = message
        releaseIfIdle()
    }

    internal fun serviceReady() {
        if (trip.running || !startingTrip) return
        val wall = System.currentTimeMillis()
        val now = SystemClock.elapsedRealtime()
        metrics.start(now, wall)
        tripStartedElapsedMs = now
        gaugeExtrema = emptyMap()
        calculatedExtrema = emptyMap()
        fuelMetrics.reset()
        fuelTrip = fuelMetrics.snapshot()
        gpsMotion.reset()
        lastCheckpointMs = 0
        trip = metrics.snapshot(now)
        startingTrip = false
        vehicle.enterForeground()
        sensors.start()
        openLog(wall)
        handler.removeCallbacks(ticker)
        ticker.run()
    }

    fun endTrip() {
        if (!trip.running) return
        sample(write = true)
        metrics.end(SystemClock.elapsedRealtime(), System.currentTimeMillis())
        trip = metrics.snapshot(SystemClock.elapsedRealtime())
        finishRecording()
        app.stopService(Intent(app, TripRecordingService::class.java))
        releaseIfIdle()
    }

    internal fun serviceDestroyed() {
        if (startingTrip) failStart("Trip Service Stopped Before Recording Started.")
        if (trip.running) {
            metrics.end(SystemClock.elapsedRealtime(), System.currentTimeMillis())
            trip = metrics.snapshot(SystemClock.elapsedRealtime()).copy(interrupted = true)
            tripNotice = "Trip Recording Was Interrupted."
            finishRecording()
        }
        releaseIfIdle()
    }

    private fun finishRecording() {
        handler.removeCallbacks(ticker)
        runCatching { writer?.close() }.onFailure { tripNotice = "Trip Log Error: ${it.message}" }
        writer = null
        activeLogFile = null
        saveCheckpoint(System.currentTimeMillis(), sync = true)
    }

    private fun sample(write: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val rawFix = sensors.fix
        val fix = rawFix?.takeIf { now - it.elapsedNanos / 1_000_000L in 0L..3500L }
        val speed = vehicle.readings[LiveField.SPEED].freshNumber(now, 3500L)?.times(0.44704)
        val rpm = vehicle.readings[LiveField.RPM].freshNumber(now, 3500L)
        val gear = vehicle.readings[LiveField.GEAR].freshNumber(now, 3500L)?.toInt()
        val gnssSpeed = if (fix == null) {
            gpsMotion.reset()
            null
        } else gpsMotion.accept(fix.elapsedNanos / 1_000_000L, now, fix.speedMps?.toDouble(),
            fix.horizontalAccuracyM?.toDouble(), fix.speedAccuracyMps?.toDouble())
        val selectedSpeed = speed ?: gnssSpeed
        val outsideTemp = vehicle.readings[LiveField.OUTSIDE]
            .freshNumber(now, LiveField.OUTSIDE.intervalMs + 5000L)
        val motion = vehicle.absMotion?.fresh(now, 3500L)
        val angles = motion?.inclination?.takeIf {
            speed != null && speed / 0.44704 in 0.0..JeepCalibration.MAX_INCLINATION_SPEED_MPH
        }
        val sample = TripSample(now, selectedSpeed, rpm, gear, vehicle.connected,
            fix?.altitudeM, fix?.verticalAccuracyM?.toDouble(),
            fix?.elapsedNanos?.div(1_000_000L), pitchDeg = angles?.pitch, rollDeg = angles?.roll,
            outsideTempF = outsideTemp,
            transmissionTempF = vehicle.readings[LiveField.TRANSMISSION]
                .freshNumber(now, LiveField.TRANSMISSION.freshnessMs))
        metrics.accept(sample)
        trip = metrics.snapshot(now)
        val fuelRate = if (sample.connected) vehicle.readings[LiveField.FUEL_RATE]
            .freshNumber(now, LiveField.FUEL_RATE.freshnessMs) else null
        fuelMetrics.accept(now, fuelRate, sample.state(), trip.distanceM?.div(1609.344),
            sample.speedMps != null)
        fuelTrip = fuelMetrics.snapshot()
        if (write) appendLog(wall, fix, rawFix, sample, speed, gnssSpeed)
        if (now - lastCheckpointMs >= 5000L || lastCheckpointMs == 0L) {
            saveCheckpoint(wall)
            lastCheckpointMs = now
        }
    }

    private fun openLog(utc: Long) {
        try {
            val directories = tripLogDirectories(app)
            val directory = directories.first()
            val file = TripLogFiles.reserve(directory, TripLogNames.base(utc, version = BuildConfig.VERSION_NAME), directories)
            activeLogFile = file
            writer = file.bufferedWriter(Charsets.UTF_8)
            writer?.let { it.write(TripLogSchema.header); it.flush() }
        } catch (e: Exception) {
            tripNotice = "Trip Log Error: ${e.message}"
            runCatching { writer?.close() }
            writer = null
            activeLogFile = null
        }
    }

    private fun appendLog(wall: Long, fix: GpsFix?, rawFix: GpsFix?, s: TripSample,
                          obdSpeed: Double?, gpsSpeed: Double?) {
        val log = writer ?: return
        try {
            fun live(field: LiveField) = if (s.connected)
                vehicle.readings[field].freshNumber(s.elapsedMs, field.freshnessMs) else null
            val torque = calculatedEngineTorque(live(LiveField.ACTUAL_TORQUE), live(LiveField.REFERENCE_TORQUE))
            val fuelRate = live(LiveField.FUEL_RATE)
            val motionSample = vehicle.absMotion?.takeIf { s.connected && it.fresh(s.elapsedMs, 3500L) != null }
            val analog = motionSample?.value?.analog
            val offsetsSample = vehicle.absOffsets?.takeIf { s.connected && it.fresh(s.elapsedMs, 25_000L) != null }
            val offsets = offsetsSample?.value
            val transfer = live(LiveField.TRANSFER_CASE)?.toInt()
            val row = mapOf(
                "android_utc" to Instant.ofEpochMilli(wall).toString(),
                "gps_utc" to fix?.utcMs?.let { Instant.ofEpochMilli(it).toString() },
                "elapsed_s" to trip.elapsedMs / 1000.0,
                "distance_mi" to trip.distanceM?.div(1609.344),
                "elevation_gain_ft" to trip.ascentM?.times(3.280839895),
                "elevation_loss_ft" to trip.descentM?.times(3.280839895),
                "obd_speed_mph" to obdSpeed?.times(2.236936292),
                "gps_speed_mph" to fix?.speedMps?.times(2.236936292),
                "gear" to s.gear?.let(::gearLabel),
                "engine_rpm" to s.rpm,
                "motion_state" to s.state().name,
                "latitude" to fix?.latitude,
                "longitude" to fix?.longitude,
                "altitude_ft" to fix?.altitudeM?.times(3.280839895),
                "pitch_deg" to s.pitchDeg,
                "roll_deg" to s.rollDeg,
                "coolant_temp_f" to live(LiveField.COOLANT),
                "transmission_temp_f" to live(LiveField.TRANSMISSION),
                "oil_pressure_psi" to live(LiveField.OIL),
                "battery_voltage_v" to live(LiveField.VOLTAGE),
                "outside_air_temp_f" to s.outsideTempF,
                "fuel_used_gal" to fuelTrip.usedGal,
                "avg_fuel_economy_mpg" to fuelTrip.avgMpg,
                "obd_connected" to if (s.connected) 1 else 0,
                "fuel_remaining_gal" to estimatedFuelRemaining(fuelTankCapacityGal, live(LiveField.FUEL_LEVEL)),
                "instant_fuel_economy_mpg" to instantFuelEconomy(obdSpeed?.times(2.236936292), fuelRate),
                "idle_fuel_used_gal" to fuelTrip.idleGal,
                "engine_load_pct" to live(LiveField.LOAD),
                "absolute_throttle_pct" to live(LiveField.THROTTLE),
                "relative_throttle_pct" to live(LiveField.RELATIVE_THROTTLE),
                "calculated_engine_torque_lb_ft" to torque,
                "calculated_horsepower_hp" to calculatedHorsepower(torque, s.rpm),
                "intake_air_temp_f" to live(LiveField.INTAKE),
                "trip_speed_mph" to s.speedMps?.times(2.236936292),
                "speed_source" to if (obdSpeed != null) "OBD" else if (gpsSpeed != null) "GPS" else "",
                "gps_horizontal_accuracy_m" to rawFix?.horizontalAccuracyM,
                "gps_vertical_accuracy_m" to rawFix?.verticalAccuracyM,
                "gps_speed_accuracy_mps" to rawFix?.speedAccuracyMps,
                "gps_fix_age_ms" to rawFix?.let { (s.elapsedMs - it.elapsedNanos / 1_000_000L).takeIf { age -> age >= 0L } },
                "transfer_case_status_code" to transfer,
                "transfer_case_status" to transfer?.let(::transferCaseLabel),
                "transfer_case_low_range_ratio" to live(LiveField.LOW_RANGE_RATIO),
                "steering_angle_deg" to analog?.frontWheelDeg,
                "steering_wheel_angle_deg" to analog?.steeringWheelDeg,
                "steering_angle_raw" to analog?.steeringRaw,
                "longitudinal_acceleration_mps2" to analog?.longitudinalMps2,
                "lateral_acceleration_mps2" to analog?.lateralMps2,
                "yaw_rate_deg_per_s" to analog?.yawDegPerSecond,
                "longitudinal_acceleration_raw" to analog?.longitudinalRaw,
                "lateral_acceleration_raw" to analog?.lateralRaw,
                "yaw_rate_raw" to analog?.yawRaw,
                "longitudinal_acceleration_offset_mps2" to offsets?.longitudinalMps2,
                "lateral_acceleration_offset_mps2" to offsets?.lateralMps2,
                "yaw_rate_offset_deg_per_s" to offsets?.yawDegPerSecond,
                "abs_analog_data_hex" to analog?.data?.let(::dataHex),
                "abs_offsets_data_hex" to offsets?.data?.let(::dataHex),
                "abs_analog_age_ms" to motionSample?.let { s.elapsedMs - it.measuredAtMs },
                "abs_offsets_age_ms" to offsetsSample?.let { s.elapsedMs - it.measuredAtMs }
            ) + logOnlyFields.associate { field -> requireNotNull(field.logOnlyColumn) to live(field) }
            val line = TripLogSchema.line(row)
            log.write(line)
            log.flush()
        } catch (e: Exception) {
            tripNotice = "Trip Log Error: ${e.message}"
            runCatching { log.close() }
            writer = null
            activeLogFile = null
        }
    }

    private fun saveCheckpoint(wall: Long, sync: Boolean = false) {
        val s = trip
        val json = JSONObject().apply {
            put("started", s.started)
            put("running", s.running)
            put("interrupted", s.interrupted)
            put("elapsed", s.elapsedMs)
            put("distance", s.distanceM)
            put("ascent", s.ascentM)
            put("descent", s.descentM)
            put("min", s.minAltitudeM)
            put("max", s.maxAltitudeM)
            put("min_pitch", s.minPitchDeg)
            put("max_pitch", s.maxPitchDeg)
            put("min_roll", s.minRollDeg)
            put("max_roll", s.maxRollDeg)
            put("disconnect", s.disconnectMs)
            put("start", s.startUtcMs)
            put("end", s.endUtcMs ?: wall)
            for (state in MotionState.values()) put(state.name, s.duration(state))
            put("moving_gear_ms", JSONObject().apply {
                for (gear in MovingGear.values()) put(gear.name, s.movingGearMs[gear] ?: 0L)
            })
            put("min_outside_temp_f", s.minOutsideTempF)
            put("max_outside_temp_f", s.maxOutsideTempF)
            put("avg_outside_temp_f", s.avgOutsideTempF)
            put("max_speed_mps", s.maxSpeedMps)
            put("avg_altitude_distance_m", s.avgAltitudeDistanceM)
            put("avg_altitude_time_m", s.avgAltitudeTimeM)
            put("min_transmission_temp_f", s.minTransmissionTempF)
            put("max_transmission_temp_f", s.maxTransmissionTempF)
            put("avg_transmission_temp_f", s.avgTransmissionTempF)
            put("engine_running_ms", s.engineRunningMs)
            put("fuel_trip", JSONObject().apply {
                put("used_gal", fuelTrip.usedGal)
                put("idle_gal", fuelTrip.idleGal)
                put("matched_distance_mi", fuelTrip.matchedDistanceMi)
                put("matched_fuel_gal", fuelTrip.matchedFuelGal)
                put("has_gaps", fuelTrip.hasGaps)
            })
            put("calculated_extrema", JSONObject().apply {
                for ((metric, range) in calculatedExtrema) {
                    put(metric.name, JSONObject().apply {
                        put("min", range.minimum)
                        put("max", range.maximum)
                    })
                }
            })
            put("gauge_extrema", JSONObject().apply {
                for ((field, range) in gaugeExtrema) {
                    put(field.name, JSONObject().apply {
                        put("min", range.minimum)
                        put("max", range.maximum)
                    })
                }
            })
        }
        val edit = prefs.edit().putString("snapshot", json.toString())
        if (sync) edit.commit() else edit.apply()
    }

    private fun loadGaugeExtrema(): Map<LiveField, GaugeExtrema> = runCatching {
        val json = JSONObject(prefs.getString("snapshot", "{}") ?: "{}")
        if (!json.optBoolean("started")) return@runCatching emptyMap<LiveField, GaugeExtrema>()
        val ranges = json.optJSONObject("gauge_extrema") ?: return@runCatching emptyMap<LiveField, GaugeExtrema>()
        gaugeDetailFields.filter { it != LiveField.GEAR }.mapNotNull { field ->
            val entry = ranges.optJSONObject(field.name) ?: return@mapNotNull null
            val min = entry.optDouble("min")
            val max = entry.optDouble("max")
            if (min.isFinite() && max.isFinite() && min <= max) field to GaugeExtrema(min, max) else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun loadFuelTrip(): FuelTripSnapshot = runCatching {
        val root = JSONObject(prefs.getString("snapshot", "{}") ?: "{}")
        if (!root.optBoolean("started")) return@runCatching FuelTripSnapshot()
        val json = root.optJSONObject("fuel_trip") ?: return@runCatching FuelTripSnapshot()
        fun number(key: String) = json.optDouble(key).takeIf { it.isFinite() && it >= 0.0 }
        FuelTripSnapshot(number("used_gal"), number("idle_gal"), number("matched_distance_mi") ?: 0.0,
            number("matched_fuel_gal") ?: 0.0, json.optBoolean("has_gaps"))
    }.getOrDefault(FuelTripSnapshot())

    private fun loadCalculatedExtrema(): Map<CalculatedPerformance, GaugeExtrema> = runCatching {
        val root = JSONObject(prefs.getString("snapshot", "{}") ?: "{}")
        if (!root.optBoolean("started")) return@runCatching emptyMap<CalculatedPerformance, GaugeExtrema>()
        val ranges = root.optJSONObject("calculated_extrema") ?: return@runCatching emptyMap<CalculatedPerformance, GaugeExtrema>()
        CalculatedPerformance.values().mapNotNull { field ->
            val entry = ranges.optJSONObject(field.name) ?: return@mapNotNull null
            val min = entry.optDouble("min")
            val max = entry.optDouble("max")
            if (min.isFinite() && max.isFinite() && min <= max) field to GaugeExtrema(min, max) else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun loadCheckpoint(): TripSnapshot = runCatching {
        val json = JSONObject(prefs.getString("snapshot", "{}") ?: "{}")
        if (!json.optBoolean("started")) return@runCatching TripSnapshot()
        fun number(key: String): Double? = json.optDouble(key).takeIf { it.isFinite() }
        TripSnapshot(
            started = true, running = false, interrupted = json.optBoolean("running") || json.optBoolean("interrupted"),
            elapsedMs = json.optLong("elapsed"), distanceM = number("distance"),
            ascentM = number("ascent"), descentM = number("descent"),
            minAltitudeM = number("min"), maxAltitudeM = number("max"),
            durations = MotionState.values().associateWith { state -> json.optLong(state.name) },
            disconnectMs = json.optLong("disconnect"), startUtcMs = json.optLong("start"),
            endUtcMs = json.optLong("end").takeIf { it > 0 },
            minPitchDeg = number("min_pitch"), maxPitchDeg = number("max_pitch"),
            minRollDeg = number("min_roll"), maxRollDeg = number("max_roll"),
            movingGearMs = json.optJSONObject("moving_gear_ms")?.let { gearTimes ->
                MovingGear.values().associateWith { gear -> gearTimes.optLong(gear.name).coerceAtLeast(0L) }
            } ?: emptyMap(),
            minOutsideTempF = number("min_outside_temp_f"),
            maxOutsideTempF = number("max_outside_temp_f"),
            avgOutsideTempF = number("avg_outside_temp_f"),
            maxSpeedMps = number("max_speed_mps"),
            avgAltitudeDistanceM = number("avg_altitude_distance_m"),
            avgAltitudeTimeM = number("avg_altitude_time_m"),
            minTransmissionTempF = number("min_transmission_temp_f"),
            maxTransmissionTempF = number("max_transmission_temp_f"),
            avgTransmissionTempF = number("avg_transmission_temp_f"),
            engineRunningMs = json.optLong("engine_running_ms", -1L).takeIf { it >= 0L }
        )
    }.getOrDefault(TripSnapshot())
}

class TripRecordingService : Service() {
    private val runtime get() = DashboardRuntime.get(application)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val types = runtime.serviceTypes()
            check(types != 0) { "Location or Bluetooth Access Required" }
            val manager = requireNotNull(getSystemService(NotificationManager::class.java))
            manager.createNotificationChannel(NotificationChannel("trip", "Trip Recording", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, "trip")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Jeep Dashboard")
                .setContentText("Trip Recording")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            startForeground(208, notification, types)
            if (!runtime.startingTrip && !runtime.trip.running) {
                stopSelf()
                return START_NOT_STICKY
            }
            if (wakeLock == null) {
                wakeLock = requireNotNull(getSystemService(PowerManager::class.java))
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jeepdashboard:trip")
                    .apply { setReferenceCounted(false); acquire() }
            }
            runtime.serviceReady()
        } catch (e: Exception) {
            runtime.failStart("Trip Service Error: ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runtime.serviceDestroyed()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
