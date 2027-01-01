package com.jeffgrove.jeepdashboard

import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    // This is read whenever sensor samples recompose the screen. Android
    // reports rotation from the device's natural orientation, not portrait.
    val motion = model.motion
    val rotation = activity.display?.rotation ?: Surface.ROTATION_0
    BoxWithConstraints(
        modifier = modifier.fillMaxSize().padding(12.dp)
    ) {
        if (maxWidth >= 600.dp) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    GpsPanel(model, requestLocationPermission)
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    MotionPanel(model, motion, rotation)
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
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
        SensorRow("GPS Hardware Advertised", if (model.gpsAdvertised) "Yes" else "No")
        SensorRow("GPS Provider", if (model.gpsProviderPresent) "Present" else "Absent")
        Text(model.gpsStatus, fontSize = 16.sp,
            color = if (model.fix != null && (model.fixAgeSeconds ?: 6L) <= 5L) green else Color.LightGray)
        if (!model.precisePermission && model.gpsProviderPresent) {
            SensorButton("Allow Precise Location", onClick = requestPermission)
        }
        val fix = model.fix
        SensorRow("Satellites Reported", model.satellites?.toString() ?: "—")
        SensorRow("Satellites Used In Fix", model.usedSatellites?.toString() ?: "—")
        Text(model.gnssStatus, color = Color.LightGray, fontSize = 13.sp)
        SensorRow("Latitude", fix?.let { number("%.6f", it.latitude) } ?: "—", unit = "deg")
        SensorRow("Longitude", fix?.let { number("%.6f", it.longitude) } ?: "—", unit = "deg")
        SensorRow("Horizontal Accuracy", fix?.horizontalAccuracyM?.let {
            number("± %.1f", it)
        } ?: "—", unit = "m")
        SensorRow("Altitude WGS84", fix?.altitudeM?.let { number("%.1f", it * 3.280839895) } ?: "—", unit = "ft")
        SensorRow("Vertical Accuracy", fix?.verticalAccuracyM?.let {
            number("± %.1f", it)
        } ?: "—", unit = "m")
        SensorRow("Ground Speed", fix?.speedMps?.let { number("%.1f", it * 2.236936292) } ?: "—", unit = "mph")
        SensorRow("Course Over Ground", fix?.bearingDegrees?.let { number("%.1f", it) } ?: "—", unit = "deg")
        SensorRow("Fix Age", model.fixAgeSeconds?.toString() ?: "—", unit = "s")
    }
}

@Composable
private fun MotionPanel(model: DeviceSensorModel, motion: MotionReading, rotation: Int) {
    val gravity = motion.gravity
    val angles = gravity?.let { InclinationMath.angles(it, rotation, model.calibration) }
    Column(
        modifier = Modifier.fillMaxWidth().background(panel).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text("Motion Sensors", color = Color.White, fontSize = 21.sp)
        Text(
            if (model.calibration != null) "Tablet inclination test — zero applied"
            else "Tablet inclination test — uncalibrated",
            color = Color.LightGray, fontSize = 13.sp
        )
        Text(motion.gravitySource, color = Color.LightGray, fontSize = 12.sp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AngleValue("Pitch", angles?.pitch, "Positive: nose up", Modifier.weight(1f))
            AngleValue("Roll", angles?.roll, "Positive: right down", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SensorButton("Zero", enabled = gravity != null,
                modifier = Modifier.weight(1f), onClick = model::zeroInclination)
            SensorButton("Clear Zero", enabled = model.calibration != null,
                modifier = Modifier.weight(1f), onClick = model::clearCalibration)
        }
        if (model.calibrationNotice.isNotEmpty()) {
            Text(model.calibrationNotice, color = Color.LightGray, fontSize = 13.sp)
        }

        Text("Device Axes (Natural Orientation)", color = Color.White, fontSize = 16.sp)
        Column(
            modifier = Modifier.fillMaxWidth().background(Color.Black).padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            VectorTableRow("Sensor", listOf("X", "Y", "Z"), heading = true)
            VectorTableRow("Accel", vectorValues(motion.acceleration), unit = "m/s²")
            VectorTableRow("Android Gravity", vectorValues(motion.rawGravity), unit = "m/s²")
            VectorTableRow("Gravity Used", vectorValues(gravity), unit = "m/s²")
            VectorTableRow("Gyroscope", vectorValues(motion.gyro), unit = "rad/s")
        }
        SensorRow("Acceleration Magnitude", motion.acceleration?.let {
            number("%.3f", it.length())
        } ?: "—", unit = "m/s²")
        HardwareSensorInfo("Accelerometer", model.accelerometerInfo)
        HardwareSensorInfo("Android Gravity", model.gravityInfo)
        HardwareSensorInfo("Gyroscope", model.gyroscopeInfo)
    }
}

@Composable
private fun HardwareSensorInfo(label: String, info: SensorHardwareInfo) {
    val text = buildAnnotatedString {
        append(parameterTitle(label))
        append(": ")
        append(info.name ?: "Not Available")
        if (info.resolution != null) {
            append(" · ")
            append(parameterTitle("Resolution", info.unit))
            append(": ")
            append(info.resolution.toString())
        }
    }
    Text(text, color = Color.LightGray, fontSize = 12.sp)
}

@Composable
private fun AngleValue(label: String, value: Double?, detail: String, modifier: Modifier) {
    Column(
        modifier = modifier.background(Color.Black).padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(parameterTitle(label, "deg"), fontSize = 14.sp, color = Color.LightGray)
        Text(
            value?.takeIf { it.isFinite() }?.let { number("%+.1f", it) } ?: "—",
            color = green, fontSize = 25.sp
        )
        Text(detail, color = Color.LightGray, fontSize = 11.sp)
    }
}

private fun vectorValues(vector: SensorVector?): List<String> =
    if (vector == null) listOf("—", "—", "—")
    else listOf(vector.x, vector.y, vector.z).map { number("%+.3f", it) }

@Composable
private fun VectorTableRow(label: String, values: List<String>, heading: Boolean = false, unit: String = "") {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(parameterTitle(label, unit), modifier = Modifier.weight(1.5f), color = Color.LightGray, fontSize = 12.sp)
        values.forEach { value ->
            Text(value, modifier = Modifier.weight(1f),
                color = if (heading) Color.LightGray else Color.White,
                fontSize = 12.sp, textAlign = TextAlign.End, maxLines = 1)
        }
    }
}

@Composable
private fun SensorRow(label: String, value: String, unit: String = "") {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(parameterTitle(label, unit), modifier = Modifier.weight(1f), color = Color.LightGray, fontSize = 15.sp)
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
