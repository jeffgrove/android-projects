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
import android.provider.DocumentsContract
import android.os.Handler
import android.os.Environment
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
    private val gpsMotion = GpsMotionFilter()
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = app.getSharedPreferences("trip_checkpoint", 0)
    private val settingsPrefs = app.getSharedPreferences("dashboard_settings", 0)
    var inclineConfig by mutableStateOf(loadInclineConfig())
        private set
    var backupFolder by mutableStateOf(settingsPrefs.getString("backup_folder", null)?.let(Uri::parse))
        private set
    var backupEnabled by mutableStateOf(settingsPrefs.getBoolean("backup_enabled", true))
        private set
    var backupStatus by mutableStateOf(when {
        !backupEnabled -> "SD Backup Disabled"
        backupFolder == null -> "Automatic SD Backup"
        else -> "Custom SD Backup Configured"
    })
        private set
    private var sdMirror: SdTripMirror? = null
    private var logGeneration = 0L
    private var visible = false
    private var writer: BufferedWriter? = null
    private var lastCheckpointMs = 0L
    var trip by mutableStateOf(loadCheckpoint())
        private set
    private var tripStartedElapsedMs = Long.MAX_VALUE
    var gaugeExtrema by mutableStateOf(loadGaugeExtrema())
        private set

    init {
        vehicle.readingListener = ::recordGaugeReading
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

    fun configureBackupFolder(uri: Uri) {
        if (trip.running || startingTrip) return
        val previous = backupFolder
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            app.contentResolver.takePersistableUriPermission(uri, flags)
            logGeneration++
            settingsPrefs.edit().putString("backup_folder", uri.toString())
                .putBoolean("backup_enabled", true).apply()
            backupFolder = uri
            backupEnabled = true
            backupStatus = "Custom SD Backup Configured"
            if (previous != null && previous != uri)
                runCatching { app.contentResolver.releasePersistableUriPermission(previous, flags) }
        } catch (e: Exception) {
            backupStatus = "Could Not Select Backup Folder: ${e.message}"
        }
    }

    fun useDefaultBackup(enabled: Boolean = true) {
        if (trip.running || startingTrip) return
        val previous = backupFolder
        logGeneration++
        settingsPrefs.edit().remove("backup_folder").putBoolean("backup_enabled", enabled).apply()
        backupFolder = null
        backupEnabled = enabled
        backupStatus = if (enabled) "Automatic SD Backup" else "SD Backup Disabled"
        previous?.let {
            runCatching { app.contentResolver.releasePersistableUriPermission(it,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
    }

    val backupFolderName: String
        get() = when {
            !backupEnabled -> "Disabled"
            backupFolder == null -> "SD Card / Android/data/${app.packageName}/files/trips"
            else -> backupFolder?.let { uri ->
                runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: uri.toString()
            } ?: "Automatic SD Card Folder"
        }

    private fun recordGaugeReading(field: LiveField, reading: Reading) {
        if (!trip.running || !reading.valid || reading.measuredAtMs < tripStartedElapsedMs) return
        val rpm = vehicle.readings[LiveField.RPM].freshNumber(reading.measuredAtMs, 3500L)
        val old = gaugeExtrema[field]
        val next = accumulateGaugeExtrema(field, old, reading.numeric, rpm)
        if (next != null && next != old) gaugeExtrema = gaugeExtrema + (field to next)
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
            tripNotice = "Enable Precise Location or Bluetooth Access in Diagnostics Before Starting a Trip."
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
        sdMirror?.finish()
        sdMirror = null
        saveCheckpoint(System.currentTimeMillis(), sync = true)
    }

    private fun sample(write: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val fix = sensors.fix?.takeIf { now - it.elapsedNanos / 1_000_000L in 0L..3500L }
        val speed = vehicle.readings[LiveField.SPEED].freshNumber(now, 3500L)?.times(0.44704)
        val rpm = vehicle.readings[LiveField.RPM].freshNumber(now, 3500L)
        val gear = vehicle.readings[LiveField.GEAR].freshNumber(now, 3500L)?.toInt()
        val gnssSpeed = if (fix == null) {
            gpsMotion.reset()
            null
        } else gpsMotion.accept(fix.elapsedNanos / 1_000_000L, now, fix.speedMps?.toDouble(),
            fix.horizontalAccuracyM?.toDouble(), fix.speedAccuracyMps?.toDouble())
        val selectedSpeed = speed ?: gnssSpeed
        val sample = TripSample(now, selectedSpeed, rpm, gear, vehicle.connected,
            fix?.altitudeM, fix?.verticalAccuracyM?.toDouble(),
            fix?.elapsedNanos?.div(1_000_000L))
        metrics.accept(sample)
        trip = metrics.snapshot(now)
        if (write) appendLog(wall, fix, sample, speed, gnssSpeed)
        if (now - lastCheckpointMs >= 5000L || lastCheckpointMs == 0L) {
            saveCheckpoint(wall)
            lastCheckpointMs = now
        }
    }

    private fun openLog(utc: Long) {
        val generation = ++logGeneration
        try {
            // Prefer the existing primary app-specific path when it is non-removable.
            // If a device treats removable storage as primary, use private internal storage instead.
            val directory = runCatching {
                app.getExternalFilesDir("trips")?.takeIf { path ->
                    !Environment.isExternalStorageRemovable(path) &&
                        Environment.getExternalStorageState(path) == Environment.MEDIA_MOUNTED
                }
            }.getOrNull() ?: File(app.filesDir, "trips")
            check(directory.isDirectory || directory.mkdirs()) { "Trip Log Directory Unavailable" }
            val backup = if (!backupEnabled) {
                backupStatus = "SD Backup Disabled"
                null
            } else try {
                TripBackupStorage.prepare(app, directory, backupFolder).also {
                    if (it == null) backupStatus = "No Writable SD Card; Recording Internally"
                }
            } catch (e: Exception) {
                backupStatus = "SD Backup Unavailable: ${e.message}"
                tripNotice = "SD Backup Unavailable; Recording Internally."
                null
            }
            val remoteNames = backup?.names.orEmpty().map { it.lowercase(java.util.Locale.ROOT) }.toSet()
            val base = TripLogNames.base(utc)
            // createNewFile is atomic and will not truncate existing logs.
            val existing = remoteNames + directory.list().orEmpty().map { it.lowercase(java.util.Locale.ROOT) }
            var index = 0
            var file = File(directory, TripLogNames.candidate(base, index))
            while (file.name.lowercase(java.util.Locale.ROOT) in existing || !file.createNewFile()) {
                file = File(directory, TripLogNames.candidate(base, ++index))
            }
            writer = file.bufferedWriter(Charsets.UTF_8)
            val header = "android_utc\tgps_utc\telapsed_s\tobd_speed_mph\tgps_speed_mph\ttrip_speed_mph\tspeed_source\tgear\trpm\tlatitude\tlongitude\taltitude_ft\tcoolant_f\ttransmission_f\toil_psi\tbattery_v\tobd_connected\tmotion_state\tdistance_mi\televation_gain_ft\televation_loss_ft\n"
            writer?.let { it.write(header); it.flush() }
            if (backup != null) {
                val chosen = file.name
                backupStatus = "Opening SD Backup"
                try {
                    sdMirror = SdTripMirror({ backup.openWriter(chosen) }) { message, failed ->
                        handler.post {
                            if (logGeneration == generation) {
                                backupStatus = message
                                if (failed && !tripNotice.startsWith("Trip Log Error"))
                                    tripNotice = "$message; Internal Log Retained."
                            }
                        }
                    }.also { it.append(header) }
                } catch (e: Exception) {
                    backupStatus = "SD Backup Failed: ${e.message}"
                    tripNotice = "SD Backup Failed; Recording Internally."
                    sdMirror?.finish()
                    sdMirror = null
                }
            }
        } catch (e: Exception) {
            tripNotice = "Trip Log Error: ${e.message}"
            runCatching { writer?.close() }
            writer = null
            sdMirror?.finish()
            sdMirror = null
        }
    }

    private fun appendLog(wall: Long, fix: GpsFix?, s: TripSample, obdSpeed: Double?, gpsSpeed: Double?) {
        val log = writer ?: return
        try {
            fun live(field: LiveField) = vehicle.readings[field].freshNumber(s.elapsedMs, field.intervalMs + 5000L)
            val row = listOf(
                Instant.ofEpochMilli(wall).toString(), fix?.utcMs?.let { Instant.ofEpochMilli(it).toString() },
                trip.elapsedMs / 1000.0, obdSpeed?.times(2.236936292), fix?.speedMps?.times(2.236936292),
                s.speedMps?.times(2.236936292), if (obdSpeed != null) "OBD" else if (gpsSpeed != null) "GPS" else "",
                s.gear?.let(::gearLabel), s.rpm, fix?.latitude, fix?.longitude, fix?.altitudeM?.times(3.280839895),
                live(LiveField.COOLANT), live(LiveField.TRANSMISSION), live(LiveField.OIL), live(LiveField.VOLTAGE),
                if (s.connected) 1 else 0, s.state().name, trip.distanceM?.div(1609.344),
                trip.ascentM?.times(3.280839895), trip.descentM?.times(3.280839895)
            )
            val line = row.joinToString("\t") { it?.toString() ?: "" } + "\n"
            log.write(line)
            log.flush()
            sdMirror?.append(line)
        } catch (e: Exception) {
            tripNotice = "Trip Log Error: ${e.message}"
            runCatching { log.close() }
            writer = null
            sdMirror?.finish()
            sdMirror = null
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
            minRollDeg = number("min_roll"), maxRollDeg = number("max_roll")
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
