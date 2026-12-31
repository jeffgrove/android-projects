package com.jeffgrove.jeepdashboard

import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.Locale

private val green = Color(0xFF81C995)
private val panel = Color(0xFF161616)

@Composable
fun DeviceSensorScreen(
    activity: ComponentActivity,
    model: DeviceSensorModel,
    requestLocationPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    DisposableEffect(activity, model) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> model.start()
                Lifecycle.Event.ON_PAUSE -> model.stop()
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) model.start()
        onDispose {
            activity.lifecycle.removeObserver(observer)
            model.stop()
        }
    }

    // This is read whenever sensor samples recompose the screen. Android
    // reports rotation from the device's natural orientation, not portrait.
    val motion = model.motion
    val rotation = activity.display?.rotation ?: Surface.ROTATION_0
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)
    ) {
        if (maxWidth >= 600.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    GpsPanel(model, requestLocationPermission)
                }
                Column(modifier = Modifier.weight(1f)) {
                    MotionPanel(model, motion, rotation)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                GpsPanel(model, requestLocationPermission)
                MotionPanel(model, motion, rotation)
            }
        }
    }
}

@Composable
private fun GpsPanel(model: DeviceSensorModel, requestPermission: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().background(panel).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("Internal GPS", color = Color.White, fontSize = 23.sp)
        SensorRow("GPS hardware advertised", if (model.gpsAdvertised) "Yes" else "No")
        SensorRow("GPS provider", if (model.gpsProviderPresent) "Present" else "Absent")
        Text(model.gpsStatus, fontSize = 16.sp,
            color = if (model.fix != null && (model.fixAgeSeconds ?: 6L) <= 5L) green else Color.LightGray)
        if (!model.precisePermission && model.gpsProviderPresent) {
            SensorButton("Allow precise location", onClick = requestPermission)
        }
        val fix = model.fix
        SensorRow("Satellites reported", model.satellites?.toString() ?: "—")
        SensorRow("Satellites used in fix", model.usedSatellites?.toString() ?: "—")
        Text(model.gnssStatus, color = Color.LightGray, fontSize = 13.sp)
        SensorRow("Latitude", fix?.let { number("%.6f°", it.latitude) } ?: "—")
        SensorRow("Longitude", fix?.let { number("%.6f°", it.longitude) } ?: "—")
        SensorRow("Horizontal accuracy", fix?.horizontalAccuracyM?.let {
            number("± %.1f m", it)
        } ?: "—")
        SensorRow("Altitude (WGS84)", fix?.altitudeM?.let { number("%.1f ft", it * 3.280839895) } ?: "—")
        SensorRow("Vertical accuracy", fix?.verticalAccuracyM?.let {
            number("± %.1f m", it)
        } ?: "—")
        SensorRow("Ground speed", fix?.speedMps?.let { number("%.1f mph", it * 2.236936292) } ?: "—")
        SensorRow("Course over ground", fix?.bearingDegrees?.let { number("%.1f°", it) } ?: "—")
        SensorRow("Fix age", model.fixAgeSeconds?.let { "${it}s" } ?: "—")
    }
}

@Composable
private fun MotionPanel(model: DeviceSensorModel, motion: MotionReading, rotation: Int) {
    val gravity = motion.gravity
    val angles = gravity?.let { InclinationMath.angles(it, rotation, model.calibration) }
    Column(
        modifier = Modifier.fillMaxWidth().background(panel).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("Accelerometer / inclination", color = Color.White, fontSize = 23.sp)
        Text(
            if (model.calibration != null) "Calibrated to mounting reference"
            else "Uncalibrated — screen upright, facing driver",
            color = Color.LightGray, fontSize = 14.sp
        )
        Text(motion.gravitySource, color = Color.LightGray, fontSize = 14.sp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AngleValue("Pitch", angles?.pitch, "Positive: nose up", Modifier.weight(1f))
            AngleValue("Roll", angles?.roll, "Positive: right down", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SensorButton("Zero inclination", enabled = gravity != null,
                modifier = Modifier.weight(1f), onClick = model::zeroInclination)
            SensorButton("Clear zero", enabled = model.calibration != null,
                modifier = Modifier.weight(1f), onClick = model::clearCalibration)
        }
        if (model.calibrationNotice.isNotEmpty()) {
            Text(model.calibrationNotice, color = Color.LightGray, fontSize = 14.sp)
        }
        Text("Device axes (natural orientation)", color = Color.White, fontSize = 17.sp)
        Text("Accelerometer: ${model.accelerometerInfo}", color = Color.LightGray, fontSize = 13.sp)
        VectorRows(motion.acceleration, "m/s²")
        SensorRow("Acceleration magnitude", motion.acceleration?.let { number("%.3f m/s²", it.length()) } ?: "—")
        Text("Gravity: ${model.gravityInfo}", color = Color.LightGray, fontSize = 13.sp)
        VectorRows(gravity, "m/s²")
        Text("Gyroscope: ${model.gyroscopeInfo}", color = Color.LightGray, fontSize = 13.sp)
        VectorRows(motion.gyro, "rad/s")
    }
}

@Composable
private fun AngleValue(label: String, value: Double?, detail: String, modifier: Modifier) {
    Column(
        modifier = modifier.background(Color.Black).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, fontSize = 16.sp, color = Color.LightGray)
        Text(
            value?.takeIf { it.isFinite() }?.let { number("%+.1f°", it) } ?: "—",
            color = green, fontSize = 30.sp
        )
        Text(detail, color = Color.LightGray, fontSize = 12.sp)
    }
}

@Composable
private fun VectorRows(vector: SensorVector?, unit: String) {
    SensorRow("X", vector?.let { number("%+.3f %s", it.x, unit) } ?: "—")
    SensorRow("Y", vector?.let { number("%+.3f %s", it.y, unit) } ?: "—")
    SensorRow("Z", vector?.let { number("%+.3f %s", it.z, unit) } ?: "—")
}

@Composable
private fun SensorRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), color = Color.LightGray, fontSize = 15.sp)
        Text(value, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.End)
    }
}

@Composable
private fun SensorButton(
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
    onClick: () -> Unit
) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF285A8E), contentColor = Color.White)
    ) {
        Text(label, fontSize = 14.sp)
    }
}

private fun number(format: String, vararg args: Any): String = String.format(Locale.US, format, *args)
