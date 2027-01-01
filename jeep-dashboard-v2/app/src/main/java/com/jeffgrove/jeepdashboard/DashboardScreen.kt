package com.jeffgrove.jeepdashboard

import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val background = Color(0xFF080B0F)
private val surface = Color(0xFF141B22)
private val border = Color(0xFF34414D)
private val primaryText = Color(0xFFF2F5F7)
private val secondaryText = Color(0xFFA4B2BF)
private val accent = Color(0xFF7DD4E2)
private val needleColor = Color(0xFFE4A65E)
private val available = Color(0xFF91D8A5)
private val tileShape = RoundedCornerShape(12.dp)
private val pages = listOf("Dashboard", "Trip", "Gauges", "Diagnostics", "Fault codes")

private fun Modifier.instrumentTile(): Modifier =
    background(surface, tileShape).border(1.dp, border, tileShape)

private fun fmt(pattern: String, vararg values: Any): String = String.format(Locale.US, pattern, *values)

private fun Reading?.liveNumber(): Double? =
    this?.takeIf { it.valid }?.numeric?.takeIf { it.isFinite() }

private fun freshFix(sensors: DeviceSensorModel): GpsFix? =
    sensors.fix?.takeIf { (sensors.fixAgeSeconds ?: Long.MAX_VALUE) <= 5L }

@Composable
fun DashboardShell(
    activity: ComponentActivity,
    vehicle: BluetoothDashboardModel,
    sensors: DeviceSensorModel,
    requestBluetooth: () -> Unit,
    requestLocation: () -> Unit
) {
    var page by rememberSaveable { mutableStateOf("Dashboard") }
    var diagnostic by rememberSaveable { mutableStateOf("Vehicle data") }
    var localTime by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(activity) {
        while (true) {
            localTime = DateFormat.getTimeFormat(activity).format(Date())
            delay(1000)
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(background)
        .safeDrawingPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Jeep Dashboard", color = primaryText, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", color = secondaryText, fontSize = 12.sp)
            }
            Text(localTime, color = primaryText, fontSize = 18.sp)
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when (page) {
                "Dashboard" -> MainInstruments(vehicle, sensors, requestLocation) {
                    diagnostic = "Vehicle data"
                    page = "Diagnostics"
                }
                "Trip" -> TripScreen(sensors, requestLocation)
                "Gauges" -> GaugeDetails(vehicle)
                "Diagnostics" -> Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("Vehicle data", "Device sensors").forEach { name ->
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = { diagnostic = name },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (diagnostic == name) Color(0xFF285A8E) else surface,
                                    contentColor = primaryText
                                )
                            ) { Text(name) }
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        if (diagnostic == "Vehicle data") Dashboard(vehicle, requestBluetooth)
                        else DeviceSensorScreen(activity, sensors, requestLocation)
                    }
                }
                "Fault codes" -> Column(
                    Modifier.fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Fault codes", color = primaryText, fontSize = 24.sp)
                    Text("Fault-code reading is not implemented in this release.",
                        color = secondaryText, fontSize = 16.sp)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().background(surface).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            pages.forEach { name ->
                val selected = page == name
                Column(
                    modifier = Modifier.weight(1f).heightIn(min = 60.dp)
                        .background(if (selected) Color(0xFF20333E) else surface, RoundedCornerShape(5.dp))
                        .clickable { page = name }.padding(horizontal = 2.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(name, color = if (selected) accent else secondaryText, fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun MainInstruments(
    vehicle: BluetoothDashboardModel,
    sensors: DeviceSensorModel,
    requestLocation: () -> Unit,
    openConnection: () -> Unit
) {
    val fix = freshFix(sensors)
    val obdSpeed = vehicle.readings[LiveField.SPEED].liveNumber()
    val gpsSpeed = fix?.speedMps?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }?.times(2.236936292)
    val speed = obdSpeed ?: gpsSpeed
    val source = when {
        obdSpeed != null -> "Vehicle speed"
        gpsSpeed != null -> "GPS speed"
        else -> "Speed unavailable"
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gaugeHeight = if (maxWidth >= 600.dp) 215.dp else 176.dp
        val valueSize = if (maxWidth >= 600.dp) 54 else 37
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusTile(
                    if (vehicle.connected) "OBD connected" else if (vehicle.busy) "OBD connecting" else "OBD disconnected",
                    vehicle.connected, Modifier.weight(1f), openConnection
                )
                StatusTile(
                    if (fix != null) "GPS fix" else if (!sensors.precisePermission) "Allow GPS" else "GPS waiting",
                    fix != null, Modifier.weight(1f),
                    if (!sensors.precisePermission) requestLocation else null
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentValue("Speed", speed?.let { fmt("%.1f", it) } ?: "—", "mph", source,
                    valueSize, Modifier.weight(1.45f))
                InstrumentValue("Gear", "—", "", "Unavailable", valueSize, Modifier.weight(0.8f))
                InstrumentValue("Altitude", fix?.altitudeM?.takeIf { it.isFinite() }?.let { fmt("%,.0f", it * 3.280839895) } ?: "—",
                    "ft", "GPS (WGS84)", if (valueSize > 40) 37 else 26, Modifier.weight(1.2f))
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GaugeCard("Coolant", "°F", vehicle.readings[LiveField.COOLANT].liveNumber(), 100.0, 260.0,
                    gaugeHeight, Modifier.weight(1f))
                GaugeCard("Transmission", "°F", vehicle.readings[LiveField.TRANSMISSION].liveNumber(), 80.0, 260.0,
                    gaugeHeight, Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GaugeCard("Oil pressure", "psi", null, 0.0, 100.0, gaugeHeight, Modifier.weight(1f))
                GaugeCard("Voltage", "V", vehicle.readings[LiveField.VOLTAGE].liveNumber(), 8.0, 18.0,
                    gaugeHeight, Modifier.weight(1f), decimals = 1)
            }

            TripSummary(sensors.trip)
        }
    }
}

@Composable
private fun StatusTile(label: String, ok: Boolean, modifier: Modifier, onClick: (() -> Unit)?) {
    Box(
        modifier.instrumentTile()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (ok) available else secondaryText, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun InstrumentValue(label: String, value: String, unit: String, detail: String, size: Int, modifier: Modifier) {
    Column(
        modifier.instrumentTile().heightIn(min = 126.dp).padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(label, color = secondaryText, fontSize = 14.sp)
        Text(value, color = if (value == "—") secondaryText else primaryText,
            fontSize = size.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(unit.ifEmpty { " " }, color = secondaryText, fontSize = 15.sp, maxLines = 1)
        Text(detail, color = secondaryText, fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GaugeCard(
    label: String,
    unit: String,
    value: Double?,
    minimum: Double,
    maximum: Double,
    height: Dp,
    modifier: Modifier,
    decimals: Int = 0
) {
    Column(
        modifier.instrumentTile().height(height).padding(horizontal = 10.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = primaryText, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height * 0.49f)
                val radius = minOf(size.width * 0.40f, size.height * 0.43f)
                val arcOrigin = Offset(center.x - radius, center.y - radius)
                val arcSize = Size(radius * 2f, radius * 2f)
                val start = 145f
                val sweep = 250f
                val arcWidth = 5.dp.toPx()
                drawArc(border, start, sweep, false, arcOrigin, arcSize,
                    style = Stroke(arcWidth, cap = StrokeCap.Round))
                if (value != null) {
                    val fraction = ((value - minimum) / (maximum - minimum)).coerceIn(0.0, 1.0)
                    drawArc(accent, start, (sweep * fraction).toFloat(), false, arcOrigin, arcSize,
                        style = Stroke(arcWidth, cap = StrokeCap.Round))
                }
                fun at(angle: Double, distance: Float): Offset {
                    val radians = Math.toRadians(angle)
                    return Offset(center.x + (cos(radians) * distance).toFloat(),
                        center.y + (sin(radians) * distance).toFloat())
                }
                for (i in 0..20) {
                    val angle = start + sweep * i.toDouble() / 20
                    val major = i % 5 == 0
                    val outer = radius - 9.dp.toPx()
                    val inner = outer - (if (major) 8.dp else 4.dp).toPx()
                    drawLine(if (major) secondaryText else border, at(angle, inner), at(angle, outer),
                        strokeWidth = if (major) 2.dp.toPx() else 1.dp.toPx())
                }
                if (value != null) {
                    val fraction = ((value - minimum) / (maximum - minimum)).coerceIn(0.0, 1.0)
                    val angle = start + sweep * fraction
                    drawLine(needleColor, center, at(angle, radius * 0.72f),
                        strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(needleColor, 4.dp.toPx(), center)
                }
            }
            Row(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(value?.let { fmt(if (decimals == 1) "%.1f" else "%.0f", it) } ?: "—", color = if (value != null) primaryText else secondaryText,
                    fontSize = 29.sp, fontWeight = FontWeight.SemiBold)
                Text(unit, color = secondaryText, fontSize = 14.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt("%.0f", minimum), color = secondaryText, fontSize = 12.sp)
            Text(fmt("%.0f", maximum), color = secondaryText, fontSize = 12.sp)
        }
    }
}

private fun elapsed(seconds: Long): String = fmt("%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)

@Composable
private fun TripSummary(trip: TripSnapshot) {
    Column(Modifier.fillMaxWidth().instrumentTile().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Trip", color = primaryText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(if (trip.running) "Recording" else if (trip.started) "Ended" else "Not started",
                color = if (trip.running) available else secondaryText, fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TripValue("Distance", trip.distanceM?.let { fmt("%.2f mi", it / 1609.344) } ?: "—", Modifier.weight(1f))
            TripValue("Elapsed", if (trip.started) elapsed(trip.elapsedSeconds) else "—", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TripValue("Elevation gain", trip.ascentM?.let { fmt("%,.0f ft", it * 3.280839895) } ?: "—", Modifier.weight(1f))
            TripValue("Elevation loss", trip.descentM?.let { fmt("%,.0f ft", it * 3.280839895) } ?: "—", Modifier.weight(1f))
        }
    }
}

@Composable
private fun TripValue(label: String, value: String, modifier: Modifier) {
    Column(modifier.padding(3.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = secondaryText, fontSize = 13.sp)
        Text(value, color = primaryText, fontSize = 25.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun TripScreen(sensors: DeviceSensorModel, requestLocation: () -> Unit) {
    val trip = sensors.trip
    val fix = freshFix(sensors)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TripSummary(trip)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (trip.running) sensors.endTrip() else sensors.startTrip() },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF285A8E), contentColor = primaryText)
            ) { Text(if (trip.running) "End trip" else if (trip.started) "Start new trip" else "Start trip") }
            Button(
                onClick = sensors::resetTrip,
                enabled = trip.started && !trip.running,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = surface, contentColor = primaryText)
            ) { Text("Reset trip") }
        }
        Text("GPS", color = primaryText, fontSize = 22.sp)
        DetailRow("Status", sensors.gpsStatus)
        if (!sensors.precisePermission) {
            Button(onClick = requestLocation) { Text("Allow precise location") }
        }
        DetailRow("Latitude", fix?.let { fmt("%.6f°", it.latitude) } ?: "—")
        DetailRow("Longitude", fix?.let { fmt("%.6f°", it.longitude) } ?: "—")
        DetailRow("Altitude (WGS84)", fix?.altitudeM?.let { fmt("%,.0f ft", it * 3.280839895) } ?: "—")
        DetailRow("GPS speed", fix?.speedMps?.let { fmt("%.1f mph", it * 2.236936292) } ?: "—")
        DetailRow("Horizontal accuracy", fix?.horizontalAccuracyM?.let { fmt("± %.1f m", it) } ?: "—")
        DetailRow("Vertical accuracy", fix?.verticalAccuracyM?.let { fmt("± %.1f m", it) } ?: "—")
        Text("Trip distance and elevation are GPS estimates. Poor or missing fixes are excluded. " +
            "Only elapsed time continues when the app is not in the foreground. Trip data is retained until reset, a new trip or app restart.",
            color = secondaryText, fontSize = 13.sp)
    }
}

@Composable
private fun GaugeDetails(vehicle: BluetoothDashboardModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text("Gauge details", color = primaryText, fontSize = 23.sp)
        listOf(LiveField.COOLANT, LiveField.TRANSMISSION, LiveField.VOLTAGE, LiveField.INTAKE,
            LiveField.LOAD, LiveField.THROTTLE).forEach { field ->
            val reading = vehicle.readings[field]
            DetailRow(field.label, reading?.takeIf { it.valid }?.value ?: "—")
            if (!reading?.detail.isNullOrEmpty()) {
                Text(reading?.detail.orEmpty(), color = secondaryText, fontSize = 12.sp)
            }
        }
        DetailRow("Oil pressure", "Unavailable")
        DetailRow("Gear", "Unavailable")
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().instrumentTile().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = secondaryText, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = primaryText, fontSize = 15.sp, textAlign = TextAlign.End,
            modifier = Modifier.weight(1f))
    }
}
