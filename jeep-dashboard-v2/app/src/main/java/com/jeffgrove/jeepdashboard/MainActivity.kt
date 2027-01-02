package com.jeffgrove.jeepdashboard

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import com.jeffgrove.jeepdashboard.ui.theme.JeepDashboardTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private val runtime by lazy { DashboardRuntime.get(application) }
    private val model get() = runtime.vehicle
    private val sensorModel get() = runtime.sensors

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            model.refreshDevices()
            model.tryAutoConnect()
            runtime.refreshServiceTypes()
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            sensorModel.refreshGps()
            runtime.refreshServiceTypes()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContent {
            JeepDashboardTheme {
                DashboardShell(
                    activity = this@MainActivity,
                    vehicle = model,
                    sensors = sensorModel,
                    runtime = runtime,
                    requestBluetooth = {
                        permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    },
                    requestLocation = {
                        locationPermissionLauncher.launch(arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ))
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        runtime.enterActivity()
    }

    override fun onStop() {
        runtime.leaveActivity(isChangingConfigurations)
        super.onStop()
    }
}

data class Reading(
    val value: String = "—",
    val detail: String = "",
    val valid: Boolean = false,
    val numeric: Double? = null,
    val measuredAtMs: Long = 0L
)

fun Reading?.freshNumber(nowMs: Long, maxAgeMs: Long): Double? =
    this?.takeIf { it.valid && isFreshSample(it.measuredAtMs, nowMs, maxAgeMs) }?.numeric?.takeIf { it.isFinite() }

/** Re-read elapsedRealtime *after* obtaining the sample. A 500 ms UI tick may
 * be older than the sample even though the sample is already valid. */
fun Reading?.freshUiNumber(lastUiTickMs: Long, maxAgeMs: Long): Double? =
    freshNumber(uiObservationTime(lastUiTickMs, SystemClock.elapsedRealtime()), maxAgeMs)

class BluetoothDashboardModel(application: Application) : AndroidViewModel(application) {
    private val bluetooth = ObdBluetooth(application)
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopRequested = AtomicBoolean(false)
    private val faultRequested = AtomicBoolean(false)

    @Volatile private var activeSession: ObdSession? = null
    private var cleared = false
    private val connectionPrefs = application.getSharedPreferences("obd_connection", 0)
    private var foreground = false
    private var autoPaused = false

    private val retryConnection = Runnable {
        if (foreground && !autoPaused && !busy) {
            retryCount++
            refreshDevices()
            tryAutoConnect()
            if (!busy) scheduleAutoRetry()
        }
    }

    var retryCount by mutableStateOf(0)
        private set
    var retryWaiting by mutableStateOf(false)
        private set
    var faultReading by mutableStateOf(false)
        private set
    var faultCodes by mutableStateOf<Map<String, List<String>?>?>(null)
        private set
    var faultReadIncomplete by mutableStateOf(false)
        private set
    val hasFaultCodes: Boolean
        get() = faultCodes?.values?.any { !it.isNullOrEmpty() } == true

    var permissionGranted by mutableStateOf(false)
        private set
    var devices by mutableStateOf<List<PairedDevice>>(emptyList())
        private set
    var selected by mutableStateOf<PairedDevice?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var identification by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    var stopping by mutableStateOf(false)
        private set
    var readings by mutableStateOf<Map<LiveField, Reading>>(emptyMap())
        private set

    var absMotion by mutableStateOf<TimedJeepSample<AbsMotion>?>(null)
        private set
    var absOffsets by mutableStateOf<TimedJeepSample<AbsOffsets>?>(null)
        private set
    var absAnalogDetail by mutableStateOf("")
        private set
    var absOffsetsDetail by mutableStateOf("")
        private set

    // Delivered on the main thread for each newly received OBD sample.
    // Trip statistics need not depend on which page is visible.
    internal var readingListener: ((LiveField, Reading) -> Unit)? = null

    init {
        refreshDevices()
    }

    fun refreshDevices() {
        if (busy) return
        permissionGranted = bluetooth.hasPermission()
        val previousAddress = selected?.address
        selected = null
        devices = emptyList()

        if (!permissionGranted) {
            status = "Bluetooth permission required."
            return
        }

        try {
            devices = bluetooth.pairedDevices()
            selected = ObdAdapterSelection.choose(
                devices, previousAddress, connectionPrefs.getString("adapter_address", null)
            )
            status = when {
                devices.isEmpty() -> "No paired devices. Pair the OBD adapter in Android Bluetooth settings."
                selected != null -> "Selected: ${selected?.name}"
                else -> "Select your paired OBD adapter."
            }
        } catch (e: Exception) {
            status = "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun enterForeground() {
        if (foreground) return
        foreground = true
        if (!busy) {
            refreshDevices()
            tryAutoConnect()
            if (!busy) scheduleAutoRetry()
        }
    }

    fun leaveForeground() {
        foreground = false
        retryWaiting = false
        retryCount = 0
        mainHandler.removeCallbacks(retryConnection)
        stopConnection()
    }

    fun tryAutoConnect() {
        if (!foreground || autoPaused || busy || !permissionGranted || selected == null) return
        startConnection()
    }

    private fun scheduleAutoRetry() {
        mainHandler.removeCallbacks(retryConnection)
        retryWaiting = foreground && !autoPaused && !busy && permissionGranted &&
            (selected != null || (devices.isEmpty() && connectionPrefs.contains("adapter_address")))
        if (retryWaiting) {
            status = "$status Retrying in 10 seconds."
            mainHandler.postDelayed(retryConnection, 10_000L)
        }
    }

    fun select(device: PairedDevice) {
        if (busy) return
        // Give a deliberate adapter choice priority over background retries.
        autoPaused = true
        retryWaiting = false
        retryCount = 0
        mainHandler.removeCallbacks(retryConnection)
        selected = device
        status = "Selected: ${device.name}"
    }

    fun connect() {
        autoPaused = false
        retryCount = 0
        startConnection()
    }

    private fun startConnection() {
        val device = selected ?: return
        if (busy) return
        mainHandler.removeCallbacks(retryConnection)
        stopRequested.set(false)
        faultRequested.set(false)
        faultReading = false
        // A reconnect does not establish that previously reported codes cleared.
        retryWaiting = false
        busy = true
        stopping = false
        connected = false
        identification = ""
        readings = emptyMap()
        absMotion = null
        absOffsets = null
        absAnalogDetail = ""
        absOffsetsDetail = ""
        status = "Connecting to ${device.name}..."

        executor.execute {
            var session: ObdSession? = null
            var finalStatus = "Disconnected."
            try {
                val link = bluetooth.session(device.address)
                session = link
                activeSession = link
                if (!stopRequested.get()) {
                    link.connect()
                    postLive { status = "Bluetooth connected. Initializing Jeep CAN..." }
                    val id = link.initialize()
                    postLive {
                        identification = id
                        status = "Discovering supported engine PIDs..."
                    }
                    val supported = link.discoverSupportedPids()
                    val fields = LiveField.values().filter { it.pid == null || requireNotNull(it.pid) in supported }
                    val initial = LiveField.values().associateWith {
                        if (it in fields) Reading(detail = "Waiting for data")
                        else Reading(detail = "Not supported by PCM")
                    }
                    postLive {
                        readings = initial
                        status = "Waiting for valid vehicle data"
                    }
                    poll(link, fields, device.address)
                }
            } catch (e: Exception) {
                if (!stopRequested.get()) {
                    finalStatus = "Connection ended: ${e.message ?: e.javaClass.simpleName}"
                }
            } finally {
                session?.close()
                activeSession = null
                val message = finalStatus
                post {
                    status = if (stopRequested.get()) "Disconnected." else message
                    busy = false
                    stopping = false
                    connected = false
                    faultReading = false
                    faultRequested.set(false)
                    // Never display old measurements as live after a disconnect.
                    readings = emptyMap()
                    absMotion = null
                    absOffsets = null
                    scheduleAutoRetry()
                }
            }
        }
    }

    fun requestFaultCodes() {
        if (!connected || faultReading) return
        faultReading = true
        faultRequested.set(true)
    }

    private fun poll(link: ObdSession, fields: List<LiveField>, address: String) {
        val nextDue = mutableMapOf<LiveField, Long>()
        // Poll the dashboard and fast fuel/torque/runtime fields each time due.
        // Spread slow diagnostic requests over 30 seconds, at most one per sweep.
        val regular = fields.filterNot { it.backgroundPoll }
        val experimental = fields.filter { it.backgroundPoll }
        val orderedFields = regular + experimental
        val startedAt = SystemClock.elapsedRealtime()
        experimental.forEachIndexed { index, field ->
            nextDue[field] = startedAt + index * field.intervalMs / experimental.size
        }
        val rejected = mutableSetOf<LiveField>()
        var lastValid = SystemClock.elapsedRealtime()
        var hasLiveReading = false
        var nextFaultCheck = 0L
        var nextAbsAnalog = 0L
        var nextAbsOffsets = 0L
        var absAnalogRejected = false
        var absOffsetsRejected = false
        var speedReading: Reading? = null
        val estimator = JeepInclinationEstimator()
        while (!stopRequested.get()) {
            var experimentalPolled = false
            for (field in orderedFields) {
                if (stopRequested.get()) return
                if (field.backgroundPoll && experimentalPolled) continue
                if (field in rejected || SystemClock.elapsedRealtime() < (nextDue[field] ?: 0L)) continue

                if (field.backgroundPoll) experimentalPolled = true
                val reply = if (field.pid == null) link.readDid(field) else link.readStandard(field)
                val now = SystemClock.elapsedRealtime()
                var interval = field.intervalMs
                val reading = if (field.pid == null) {
                    val result = when (field) {
                        LiveField.GEAR -> ObdProtocol.gear(reply)
                        LiveField.OIL -> ObdProtocol.oil(reply)
                        LiveField.TRANSMISSION -> ObdProtocol.transmission(reply)
                        LiveField.OUTSIDE -> ObdProtocol.jeepScalar(reply, JeepDid.OUTSIDE)
                        LiveField.TRANSFER_CASE -> ObdProtocol.jeepScalar(reply, JeepDid.TRANSFER_STATUS)
                        LiveField.LOW_RANGE_RATIO -> ObdProtocol.jeepScalar(reply, JeepDid.LOW_RANGE_RATIO)
                        else -> error("No enhanced decoder for $field")
                    }
                    val raw = result.raw
                    when {
                        raw != null -> Reading(field.format(raw), valid = true, numeric = field.numeric(raw), measuredAtMs = now)
                        result.explicitlyRejected -> {
                            rejected.add(field)
                            Reading(detail = "ECU rejected request: NRC %02X".format(result.negativeCode))
                        }
                        else -> {
                            interval = 10_000L
                            Reading(detail = replySummary(reply))
                        }
                    }
                } else {
                    val data = ObdProtocol.standardData(reply, requireNotNull(field.pid), field.dataBytes)
                    if (data == null) Reading(detail = replySummary(reply))
                    else ObdProtocol.unsigned(data).let { raw ->
                        Reading(field.format(raw), valid = true, numeric = field.numeric(raw), measuredAtMs = now)
                    }
                }
                if (field == LiveField.SPEED) speedReading = reading
                nextDue[field] = now + interval
                if (reading.valid && !field.logOnly) {
                    lastValid = now
                    hasLiveReading = true
                }
                postLive {
                    readings = readings + (field to reading)
                    if (reading.valid && !field.logOnly && !connected) {
                        connected = true
                        retryCount = 0
                        connectionPrefs.edit().putString("adapter_address", address).apply()
                        status = "Connected — polling vehicle data"
                    }
                    readingListener?.invoke(field, reading)
                }
                if (now - lastValid > 8_000L) throw java.io.IOException("No valid vehicle data")
            }
            // Poll the two shared ABS blocks once each, rather than repeating a
            // request for each sensor. A missing optional block never masks an
            // otherwise healthy PCM/TCM connection.
            if (!stopRequested.get() && !absAnalogRejected && SystemClock.elapsedRealtime() >= nextAbsAnalog) {
                val reply = link.readJeepDid(JeepDid.ABS_ANALOG)
                val now = SystemClock.elapsedRealtime()
                val result = ObdProtocol.jeepBlock(reply, JeepDid.ABS_ANALOG)
                val analog = result.data?.let(::AbsAnalog)
                val motion = if (analog != null) {
                    TimedJeepSample(AbsMotion(analog, estimator.accept(analog,
                        speedReading.freshNumber(now, LiveField.SPEED.freshnessMs), now)), now)
                } else {
                    estimator.reset()
                    null
                }
                absAnalogRejected = result.explicitlyRejected
                nextAbsAnalog = now + if (motion != null) 1000L else 10_000L
                postLive {
                    absMotion = motion
                    absAnalogDetail = if (motion != null) "" else replySummary(reply)
                }
            }
            if (!stopRequested.get() && !absOffsetsRejected && SystemClock.elapsedRealtime() >= nextAbsOffsets) {
                val reply = link.readJeepDid(JeepDid.ABS_OFFSETS)
                val now = SystemClock.elapsedRealtime()
                val result = ObdProtocol.jeepBlock(reply, JeepDid.ABS_OFFSETS)
                val offsets = result.data?.let { TimedJeepSample(AbsOffsets(it), now) }
                absOffsetsRejected = result.explicitlyRejected
                nextAbsOffsets = now + if (offsets != null) 10_000L else 30_000L
                postLive {
                    absOffsets = offsets
                    absOffsetsDetail = if (offsets != null) "" else replySummary(reply)
                }
            }
            // Check stored/pending codes on connection, then at a modest cadence.
            // Manual Read Fault Codes remains available. Never issue a clear command.
            if (faultRequested.getAndSet(false) ||
                (hasLiveReading && SystemClock.elapsedRealtime() >= nextFaultCheck)) {
                postLive { faultReading = true }
                val codes = link.readFaultCodes()
                nextFaultCheck = SystemClock.elapsedRealtime() + 60_000L
                postLive {
                    val old = faultCodes.orEmpty()
                    faultReadIncomplete = codes.values.any { it == null } || old.keys.any { it !in codes }
                    faultCodes = mergeFaultCodes(old, codes)
                    faultReading = false
                }
                // A diagnostic read may temporarily delay live polling.
                lastValid = SystemClock.elapsedRealtime()
            }
            if (SystemClock.elapsedRealtime() - lastValid > 8_000L) throw java.io.IOException("No valid vehicle data")
            Thread.sleep(50)
        }
    }

    private fun replySummary(reply: String): String =
        "No valid reply: " + reply.replace('\n', ' ').take(100)

    fun disconnect() {
        autoPaused = true
        retryWaiting = false
        retryCount = 0
        mainHandler.removeCallbacks(retryConnection)
        stopConnection()
    }

    private fun stopConnection() {
        if (!busy || stopping) return
        stopping = true
        connected = false
        status = "Disconnecting..."
        readings = emptyMap()
        absMotion = null
        absOffsets = null
        stopRequested.set(true)
        // Closing the socket interrupts connect/read. Keep Connect disabled
        // until the previous worker has finished and released its resources.
        activeSession?.close()
    }

    private fun post(action: () -> Unit) {
        mainHandler.post {
            if (!cleared) action()
        }
    }

    private fun postLive(action: () -> Unit) = post {
        if (!stopRequested.get()) action()
    }

    override fun onCleared() {
        cleared = true
        stopRequested.set(true)
        activeSession?.close()
        executor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onCleared()
    }
}

@Composable
fun ObdConnectionScreen(model: BluetoothDashboardModel, requestPermission: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = model.status,
            color = if (model.connected) Color(0xFF81C995) else Color.White,
            fontSize = 18.sp
        )

        if (model.identification.isNotEmpty()) {
            Text(model.identification, color = Color.LightGray, fontSize = 16.sp)
        }

        if (!model.permissionGranted) {
            DashboardButton("Allow Bluetooth Access", onClick = requestPermission)
        } else if (model.busy || model.retryWaiting) {
            DashboardButton(if (model.connected) "Disconnect" else "Cancel Connect", enabled = !model.stopping, onClick = model::disconnect)
        } else {
            DashboardButton("Refresh Paired Devices", onClick = model::refreshDevices)
            model.devices.forEach { device ->
                val prefix = if (device == model.selected) "Selected: " else ""
                DashboardButton(
                    label = "$prefix${device.name}\n${device.address}",
                    onClick = { model.select(device) }
                )
            }
            DashboardButton("Connect", enabled = model.selected != null, onClick = model::connect)
        }

        val errors = LiveField.values().mapNotNull { field ->
            val detail = model.readings[field]?.detail.orEmpty()
            if (detail.startsWith("ECU rejected") || detail.startsWith("No valid reply") ||
                (field == LiveField.ENGINE_RUNTIME && detail == "Not supported by PCM"))
                field.label to detail else null
        }
        if (errors.isNotEmpty()) {
            Text("Diagnostic Errors", color = Color.White, fontSize = 18.sp)
            for ((label, detail) in errors) {
                Text("$label: $detail", color = Color.LightGray, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun DashboardButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF285A8E),
            contentColor = Color.White,
            disabledContainerColor = Color(0xFF303030),
            disabledContentColor = Color.LightGray
        )
    ) {
        Text(label, fontSize = 16.sp)
    }
}
