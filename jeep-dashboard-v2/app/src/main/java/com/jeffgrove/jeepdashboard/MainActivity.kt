package com.jeffgrove.jeepdashboard

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import com.jeffgrove.jeepdashboard.ui.theme.JeepDashboardTheme
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val model: BluetoothTestModel by viewModels()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            model.refreshDevices()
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
                Dashboard(model) {
                    permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }
            }
        }
    }
}

/**
 * Holds the test result across screen rotations.
 * Bluetooth I/O executes off the main/UI thread.
 */
class BluetoothTestModel(application: Application) : AndroidViewModel(application) {
    private val bluetooth = ObdBluetooth(application)
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cleared = false

    var permissionGranted by mutableStateOf(false)
        private set

    var devices by mutableStateOf<List<PairedDevice>>(emptyList())
        private set

    var status by mutableStateOf("")
        private set

    var result by mutableStateOf("")
        private set

    var busy by mutableStateOf(false)
        private set

    init {
        refreshDevices()
    }

    fun refreshDevices() {
        if (busy) return

        permissionGranted = bluetooth.hasPermission()
        devices = emptyList()
        result = ""

        if (!permissionGranted) {
            status = "Bluetooth permission required."
            return
        }

        try {
            devices = bluetooth.pairedDevices()
            status = if (devices.isEmpty()) {
                "No paired devices. Pair the OBDLink in Android Bluetooth settings."
            } else {
                "Select your paired OBDLink adapter."
            }
        } catch (e: Exception) {
            status = "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    fun test(device: PairedDevice) {
        if (busy) return

        busy = true
        result = ""
        status = "Connecting to ${device.name}..."

        executor.execute {
            try {
                val response = bluetooth.identify(device.address) {
                    post {
                        status = "Bluetooth connected. Sending ATI..."
                    }
                }

                post {
                    status = "ATI response received. Test connection closed."
                    result = response
                    busy = false
                }
            } catch (e: Exception) {
                post {
                    status = "Test failed: ${e.message ?: e.javaClass.simpleName}"
                    busy = false
                }
            }
        }
    }

    private fun post(action: () -> Unit) {
        mainHandler.post {
            if (!cleared) action()
        }
    }

    override fun onCleared() {
        cleared = true
        executor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onCleared()
    }
}

@Composable
fun Dashboard(
    model: BluetoothTestModel,
    requestPermission: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Jeep Dashboard v${BuildConfig.VERSION_NAME}",
            color = Color.White,
            fontSize = 28.sp
        )

        Text(
            text = model.status,
            color = Color.White,
            fontSize = 18.sp
        )

        if (!model.permissionGranted) {
            TestButton("Allow Bluetooth access", onClick = requestPermission)
        } else {
            TestButton(
                label = "Refresh paired devices",
                enabled = !model.busy,
                onClick = model::refreshDevices
            )

            model.devices.forEach { device ->
                TestButton(
                    label = "${device.name}\n${device.address}",
                    enabled = !model.busy,
                    onClick = { model.test(device) }
                )
            }
        }

        if (model.result.isNotEmpty()) {
            Text(
                text = "ATI response:",
                color = Color.White,
                fontSize = 18.sp
            )

            Text(
                text = model.result,
                color = Color(0xFF81C995),
                fontSize = 22.sp
            )
        }
    }
}

@Composable
private fun TestButton(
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
