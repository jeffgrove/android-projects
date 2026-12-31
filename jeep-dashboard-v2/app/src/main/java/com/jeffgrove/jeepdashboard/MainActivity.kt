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
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
    private val model: BluetoothDashboardModel by viewModels()
    private val sensorModel: DeviceSensorModel by viewModels()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            model.refreshDevices()
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            sensorModel.refreshGps()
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
                var showSensors by rememberSaveable { mutableStateOf(false) }
                Column(
                    modifier = Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()
                ) {
                    Text(
                        text = "Jeep Dashboard v${BuildConfig.VERSION_NAME}",
                        color = Color.White, fontSize = 24.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showSensors = false },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (showSensors) Color(0xFF303030) else Color(0xFF285A8E),
                                contentColor = Color.White
                            )
                        ) { Text("Vehicle data") }
                        Button(
                            onClick = { showSensors = true },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (showSensors) Color(0xFF285A8E) else Color(0xFF303030),
                                contentColor = Color.White
                            )
                        ) { Text("Device sensors") }
                    }
                    if (showSensors) {
                        DeviceSensorScreen(
                            activity = this@MainActivity,
                            model = sensorModel,
                            requestLocationPermission = {
                                locationPermissionLauncher.launch(arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                ))
                            },
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Dashboard(model) {
                            permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Retain a connection across rotation, but don't poll indefinitely in
        // the background with the screen off or another app in the foreground.
        if (!isChangingConfigurations) model.disconnect()
    }
}

data class Reading(
    val value: String = "—",
    val detail: String = "",
    val valid: Boolean = false
)

class BluetoothDashboardModel(application: Application) : AndroidViewModel(application) {
    private val bluetooth = ObdBluetooth(application)
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopRequested = AtomicBoolean(false)

    @Volatile private var activeSession: ObdSession? = null
    private var cleared = false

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
            selected = devices.firstOrNull { it.address == previousAddress }
            status = if (devices.isEmpty()) {
                "No paired devices. Pair the OBDLink in Android Bluetooth settings."
            } else {
                "Select your paired OBDLink adapter."
            }
        } catch (e: Exception) {
            status = "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun select(device: PairedDevice) {
        if (busy) return
        selected = device
        status = "Selected: ${device.name}"
    }

    fun connect() {
        val device = selected ?: return
        if (busy) return
        stopRequested.set(false)
        busy = true
        stopping = false
        connected = false
        identification = ""
        readings = emptyMap()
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
                        connected = true
                        readings = initial
                        status = "Connected — polling vehicle data"
                    }
                    poll(link, fields)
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
                    // Never display old measurements as live after a disconnect.
                    readings = emptyMap()
                }
            }
        }
    }

    private fun poll(link: ObdSession, fields: List<LiveField>) {
        val nextDue = mutableMapOf<LiveField, Long>()
        val rejected = mutableSetOf<LiveField>()
        while (!stopRequested.get()) {
            for (field in fields) {
                if (stopRequested.get()) return
                if (field in rejected) continue
                if (SystemClock.elapsedRealtime() < (nextDue[field] ?: 0L)) continue

                val reply = if (field == LiveField.TRANSMISSION) {
                    link.readTransmission()
                } else {
                    link.readStandard(field)
                }
                var interval = field.intervalMs
                val reading: Reading
                if (field == LiveField.TRANSMISSION) {
                    val result = ObdProtocol.transmission(reply)
                    val raw = result.raw
                    reading = when {
                        raw != null -> Reading(field.format(raw), valid = true)
                        result.explicitlyRejected -> {
                            // As in V1, stop sending an explicitly refused DID.
                            rejected.add(field)
                            Reading(detail = "TCM rejected request: NRC %02X".format(result.negativeCode))
                        }
                        else -> {
                            interval = 30000
                            Reading(detail = replySummary(reply))
                        }
                    }
                } else {
                    val data = ObdProtocol.standardData(reply, requireNotNull(field.pid), field.dataBytes)
                    reading = if (data == null) {
                        Reading(detail = replySummary(reply))
                    } else {
                        Reading(field.format(ObdProtocol.unsigned(data)), valid = true)
                    }
                }
                nextDue[field] = SystemClock.elapsedRealtime() + interval
                postLive { readings = readings + (field to reading) }
            }
            Thread.sleep(50)
        }
    }

    private fun replySummary(reply: String): String =
        "No valid reply: " + reply.replace('\n', ' ').take(100)

    fun disconnect() {
        if (!busy || stopping) return
        stopping = true
        connected = false
        status = "Disconnecting..."
        readings = emptyMap()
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
fun Dashboard(model: BluetoothDashboardModel, requestPermission: () -> Unit) {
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
            DashboardButton("Allow Bluetooth access", onClick = requestPermission)
        } else if (model.busy) {
            DashboardButton("Disconnect", enabled = !model.stopping, onClick = model::disconnect)
        } else {
            DashboardButton("Refresh paired devices", onClick = model::refreshDevices)
            model.devices.forEach { device ->
                val prefix = if (device == model.selected) "Selected: " else ""
                DashboardButton(
                    label = "$prefix${device.name}\n${device.address}",
                    onClick = { model.select(device) }
                )
            }
            DashboardButton("Connect", enabled = model.selected != null, onClick = model::connect)
        }

        LiveField.values().forEach { field ->
            val reading = model.readings[field] ?: Reading()
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF161616))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        field.label,
                        modifier = Modifier.weight(1f),
                        fontSize = 18.sp,
                        color = Color.White
                    )
                    Text(
                        reading.value,
                        fontSize = 22.sp,
                        textAlign = TextAlign.End,
                        color = if (reading.valid) Color(0xFF81C995) else Color.LightGray
                    )
                }
                if (reading.detail.isNotEmpty()) {
                    Text(
                        reading.detail,
                        modifier = Modifier.padding(horizontal = 12.dp),
                        color = Color.LightGray,
                        fontSize = 14.sp
                    )
                }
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
