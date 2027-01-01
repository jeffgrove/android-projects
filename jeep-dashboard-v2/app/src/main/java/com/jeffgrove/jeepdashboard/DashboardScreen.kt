package com.jeffgrove.jeepdashboard

import android.graphics.Paint
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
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
private val available = Color(0xFF54C985)
private val tileShape = RoundedCornerShape(10.dp)
private val pages = listOf("Dashboard", "Trip", "Gauges", "Diagnostics", "Fault Codes")

private fun Modifier.instrumentTile(): Modifier =
    background(surface, tileShape).border(1.dp, border, tileShape)

private fun fmt(pattern: String, vararg values: Any): String = String.format(Locale.US, pattern, *values)
private fun freshFix(sensors: DeviceSensorModel, now: Long): GpsFix? =
    sensors.fix?.takeIf { now - it.elapsedNanos / 1_000_000L in 0L..5000L }
private fun BluetoothDashboardModel.number(field: LiveField, now: Long): Double? =
    readings[field].freshNumber(now, if (field in listOf(LiveField.SPEED, LiveField.RPM, LiveField.GEAR)) 3500L
        else field.intervalMs + 5000L)

@Composable
fun DashboardShell(
    activity: ComponentActivity,
    vehicle: BluetoothDashboardModel,
    sensors: DeviceSensorModel,
    runtime: DashboardRuntime,
    requestBluetooth: () -> Unit,
    requestLocation: () -> Unit
) {
    var page by rememberSaveable { mutableStateOf("Dashboard") }
    var diagnostic by rememberSaveable { mutableStateOf("Vehicle Data") }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var localTime by remember { mutableStateOf(DateFormat.getTimeFormat(activity).format(Date())) }
    LaunchedEffect(activity) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            localTime = DateFormat.getTimeFormat(activity).format(Date())
            delay(500)
        }
    }
    val openConnection = { diagnostic = "Vehicle Data"; page = "Diagnostics" }

    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Jeep Dashboard", color = primaryText, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", color = secondaryText, fontSize = 12.sp)
            }
            ConnectionIndicator(vehicle, now, openConnection)
            Text(localTime, Modifier.weight(1f), color = primaryText, fontSize = 17.sp, textAlign = TextAlign.End)
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (page) {
                "Dashboard" -> MainInstruments(vehicle, sensors, runtime, now, requestBluetooth, openConnection)
                "Trip" -> TripScreen(activity, runtime)
                "Gauges" -> GaugeDetails(vehicle, now)
                "Diagnostics" -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Vehicle Data", "Device Sensors").forEach { name ->
                            Button(modifier = Modifier.weight(1f), onClick = { diagnostic = name },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (diagnostic == name) Color(0xFF285A8E) else surface,
                                    contentColor = primaryText)) { Text(name) }
                        }
                    }
                    Box(Modifier.fillMaxSize().weight(1f)) {
                        if (diagnostic == "Vehicle Data") Dashboard(vehicle, requestBluetooth, now)
                        else DeviceSensorScreen(activity, sensors, requestLocation)
                    }
                }
                "Fault Codes" -> FaultScreen(vehicle)
            }
        }
        Row(Modifier.fillMaxWidth().background(surface).padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            pages.forEach { name ->
                val selected = page == name
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .background(if (selected) Color(0xFF20333E) else surface, RoundedCornerShape(5.dp))
                    .clickable { page = name }.padding(horizontal = 2.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Text(name, color = if (selected) accent else secondaryText, fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun ConnectionIndicator(vehicle: BluetoothDashboardModel, now: Long, openConnection: () -> Unit) {
    val connecting = !vehicle.connected && !vehicle.stopping && (vehicle.busy || vehicle.retryWaiting)
    val label = when {
        vehicle.connected -> "OBD Connected"
        connecting -> "OBD Connecting, Retry ${vehicle.retryCount}"
        else -> "OBD Disconnected"
    }
    Box(Modifier.size(48.dp).clickable(onClick = openConnection).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val color = when {
                vehicle.connected -> available
                connecting -> available.copy(alpha = if ((now / 500L) % 2L == 0L) 1f else .15f)
                else -> secondaryText.copy(alpha = .55f)
            }
            Box(Modifier.size(11.dp).background(color, CircleShape))
            if (connecting) Text(vehicle.retryCount.toString(), color = primaryText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun MainInstruments(
    vehicle: BluetoothDashboardModel,
    sensors: DeviceSensorModel,
    runtime: DashboardRuntime,
    now: Long,
    requestBluetooth: () -> Unit,
    openConnection: () -> Unit
) {
    val fix = freshFix(sensors, now)
    val speed = vehicle.number(LiveField.SPEED, now)
    val gear = vehicle.number(LiveField.GEAR, now)?.toInt()?.let(::gearLabel)
    val rpm = vehicle.number(LiveField.RPM, now)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val maxGaugeHeight = if (wide) 218.dp else 166.dp
        val valueSize = if (wide) 50 else 34
        // On a tablet, measure all non-gauge rows first and share the remaining
        // space between the two gauge rows. Do not push the Trip Summary off-screen.
        // Very short windows (including landscape) and large accessibility fonts
        // retain scrolling rather than compressing the gauges past readability.
        val fontScale = LocalDensity.current.fontScale
        val fitHeight = (if (wide) 746 else 690).dp + ((fontScale - 1f).coerceAtLeast(0f) * 240f).dp
        val fitDashboard = maxHeight >= fitHeight
        val columnModifier = if (fitDashboard) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        Column(columnModifier.padding(horizontal = 12.dp, vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val gaugeRowModifier = if (fitDashboard)
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = maxGaugeHeight)
            else Modifier.fillMaxWidth().height(maxGaugeHeight)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    when {
                        vehicle.busy || vehicle.retryWaiting -> vehicle.disconnect()
                        !vehicle.permissionGranted -> requestBluetooth()
                        else -> {
                            if (vehicle.selected == null) vehicle.refreshDevices()
                            if (vehicle.selected != null) vehicle.connect() else openConnection()
                        }
                    }
                }, enabled = !vehicle.stopping, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (vehicle.connected) surface else Color(0xFF285A8E), contentColor = primaryText)) {
                    Text(when {
                        vehicle.stopping -> "Disconnecting…"
                        vehicle.connected -> "Disconnect"
                        vehicle.busy || vehicle.retryWaiting -> "Cancel Connect"
                        else -> "Connect"
                    })
                }
                TripAction(runtime, Modifier.weight(1f), compact = true)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentValue("Speed", speed?.let { fmt("%.1f", it) } ?: "—", "mph", valueSize, wide, Modifier.weight(1.2f))
                InstrumentValue("Gear", gear ?: "—", "", valueSize, wide, Modifier.weight(.8f))
                InstrumentValue("Altitude", fix?.altitudeM?.takeIf { it.isFinite() }?.let { fmt("%,.0f", it * 3.280839895) } ?: "—",
                    "ft", if (wide) 44 else 29, wide, Modifier.weight(1.2f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentValue("Pitch", "—", "deg", if (wide) 34 else 26, wide, Modifier.weight(1f), attitude = true)
                InstrumentValue("Roll", "—", "deg", if (wide) 34 else 26, wide, Modifier.weight(1f), attitude = true)
            }
            Row(gaugeRowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GaugeCard(GaugeSpec.COOLANT, vehicle.number(LiveField.COOLANT, now), rpm, wide, Modifier.weight(1f).fillMaxHeight())
                GaugeCard(GaugeSpec.TRANSMISSION, vehicle.number(LiveField.TRANSMISSION, now), rpm, wide, Modifier.weight(1f).fillMaxHeight())
            }
            Row(gaugeRowModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GaugeCard(GaugeSpec.OIL, vehicle.number(LiveField.OIL, now), rpm, wide, Modifier.weight(1f).fillMaxHeight())
                GaugeCard(GaugeSpec.VOLTAGE, vehicle.number(LiveField.VOLTAGE, now), rpm, wide, Modifier.weight(1f).fillMaxHeight())
            }
            TripSummary(runtime.trip, wide)
            if (runtime.tripNotice.isNotBlank()) Text(runtime.tripNotice, color = secondaryText, fontSize = 14.sp)
        }
    }
}

@Composable
private fun InstrumentValue(label: String, value: String, unit: String, size: Int, wide: Boolean, modifier: Modifier,
                            attitude: Boolean = false) {
    Column(modifier.instrumentTile().heightIn(min = if (attitude) 60.dp else if (wide) 90.dp else 76.dp)
        .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val title = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(label) }
            if (unit.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Normal, color = secondaryText)) { append(" ($unit)") }
        }
        Text(title, color = primaryText, fontSize = (if (wide) 19 else 14).sp,
            lineHeight = (if (wide) 22 else 18).sp, maxLines = 1)
        Text(value, color = if (value.startsWith("—")) secondaryText else primaryText,
            fontSize = size.sp, lineHeight = (size * 1.1f).sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

private fun zoneColor(zone: GaugeZone): Color = when (zone) {
    GaugeZone.NEUTRAL -> Color(0xFF596674)
    GaugeZone.NORMAL -> Color(0xFF43BE7B)
    GaugeZone.CAUTION -> Color(0xFFE7BE44)
    GaugeZone.CRITICAL -> Color(0xFFED5256)
}

@Composable
private fun GaugeCard(spec: GaugeSpec, value: Double?, rpm: Double?, wide: Boolean, modifier: Modifier) {
    val zone = spec.zone(value, rpm)
    val numberColor = if (value == null) secondaryText else if (zone.enlargement > 1f) zoneColor(zone) else primaryText
    val numberSize = (if (wide) 34f else 27f) * zone.enlargement
    Column(modifier.instrumentTile().padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(spec.label, color = primaryText, fontSize = (if (wide) 19 else 14).sp,
            fontWeight = FontWeight.Bold, maxLines = 1, textAlign = TextAlign.Center)
        Canvas(Modifier.fillMaxWidth().weight(1f).semantics {
            contentDescription = "${spec.label} gauge, nominal ${spec.nominal} ${spec.unit}"
        }) {
            val center = Offset(size.width / 2f, size.height - 12.dp.toPx())
            val radius = minOf(size.width * .35f, center.y - 19.dp.toPx()).coerceAtLeast(1f)
            val arcOrigin = Offset(center.x - radius, center.y - radius)
            val arcSize = Size(radius * 2f, radius * 2f)
            fun at(angle: Double, distance: Float): Offset {
                val rad = Math.toRadians(angle)
                return Offset(center.x + (sin(rad) * distance).toFloat(), center.y - (cos(rad) * distance).toFloat())
            }
            val bands = spec.bands(rpm)
            for (band in bands) {
                drawArc(zoneColor(band.zone),
                    (spec.angle(band.lower) - 90).toFloat(),
                    (spec.angle(band.upper) - spec.angle(band.lower)).toFloat(), false,
                    arcOrigin, arcSize, style = Stroke(6.dp.toPx()))
            }
            fun tick(v: Double, major: Boolean) {
                val a = spec.angle(v)
                val outer = radius - 7.dp.toPx()
                val inner = outer - (if (major) 10.dp else 5.dp).toPx()
                drawLine(if (major) primaryText else secondaryText, at(a, inner), at(a, outer),
                    strokeWidth = if (major) 1.8.dp.toPx() else 1.dp.toPx())
            }
            var v = spec.minimum
            val majors = listOf(spec.minimum, spec.nominal, spec.maximum)
            while (v <= spec.maximum + .00001) {
                if (majors.none { kotlin.math.abs(it - v) < .001 }) tick(v, false)
                v += spec.tick
            }
            for (major in majors) {
                tick(major, true)
                val p = at(spec.angle(major), radius + 13.dp.toPx())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = (if (major == spec.nominal) primaryText else secondaryText).toArgb()
                    textSize = (if (wide) 14 else 12).sp.toPx()
                    textAlign = Paint.Align.CENTER
                    isFakeBoldText = major == spec.nominal
                }
                val text = fmt("%.0f", major)
                val halfWidth = paint.measureText(text) / 2
                val x = p.x.coerceIn(halfWidth, (size.width - halfWidth).coerceAtLeast(halfWidth))
                val y = (p.y - (paint.ascent() + paint.descent()) / 2)
                    .coerceIn(-paint.ascent(), (size.height - paint.descent()).coerceAtLeast(-paint.ascent()))
                drawContext.canvas.nativeCanvas.drawText(text, x, y, paint)
            }
            if (value != null) {
                val a = spec.angle(value.coerceIn(spec.minimum, spec.maximum))
                val l = at(a - 90, 4.5.dp.toPx())
                val tip = at(a, radius * .83f)
                val r = at(a + 90, 4.5.dp.toPx())
                val tail = at(a + 180, 9.dp.toPx())
                val path = Path().apply { moveTo(l.x, l.y); lineTo(tip.x, tip.y); lineTo(r.x, r.y); lineTo(tail.x, tail.y); close() }
                drawPath(path, primaryText)
                drawCircle(primaryText, 5.5.dp.toPx(), center)
                drawCircle(background, 2.2.dp.toPx(), center)
            }
        }
        // Reserve room for the largest warning value so a warning never changes the tile geometry.
        Row(Modifier.height(if (wide) 52.dp else 44.dp), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(value?.let { fmt(if (spec == GaugeSpec.VOLTAGE) "%.1f" else "%.0f", it) } ?: "—",
                color = numberColor, fontSize = numberSize.sp, lineHeight = (numberSize * 1.05f).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(spec.unit, color = secondaryText, fontSize = 14.sp)
        }
    }
}

private fun duration(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return fmt("%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)
}
private fun feet(m: Double?) = m?.let { fmt("%,.0f ft", it * 3.280839895) } ?: "—"
private fun miles(m: Double?) = m?.let { fmt("%.2f mi", it / 1609.344) } ?: "—"

@Composable
private fun TripSummary(trip: TripSnapshot, wide: Boolean) {
    Column(Modifier.fillMaxWidth().instrumentTile().padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Trip", color = primaryText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(when { trip.running -> "Recording"; trip.interrupted -> "Interrupted"; trip.started -> "Ended"; else -> "Not Started" },
                color = if (trip.running) available else secondaryText, fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TripValue("Distance", miles(trip.distanceM), wide, Modifier.weight(1f))
            TripValue("Trip Time", if (trip.started) duration(trip.elapsedMs) else "—", wide, Modifier.weight(1f))
            TripValue("Avg Moving Speed", trip.avgMovingMph?.let { fmt("%.1f mph", it) } ?: "—", wide, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TripValue("Elevation Gain", feet(trip.ascentM), wide, Modifier.weight(1f))
            TripValue("Elevation Loss", feet(trip.descentM), wide, Modifier.weight(1f))
            TripValue("Stop Time", if (trip.started) duration(trip.stopMs) else "—", wide, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TripValue(label: String, value: String, wide: Boolean, modifier: Modifier) {
    Column(modifier.padding(horizontal = 3.dp, vertical = 1.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, color = secondaryText, fontSize = (if (wide) 14 else 12).sp,
            lineHeight = (if (wide) 18 else 16).sp,
            modifier = Modifier.heightIn(min = if (wide) 18.dp else 32.dp))
        val baseSize = if (wide) 25 else 17
        val display = buildAnnotatedString {
            val index = value.lastIndexOf(' ')
            if (index > 0) {
                append(value.substring(0, index))
                withStyle(SpanStyle(color = secondaryText, fontWeight = FontWeight.Normal, fontSize = (baseSize * .6f).sp)) {
                    append(value.substring(index))
                }
            } else append(value)
        }
        Text(display, color = primaryText, fontSize = baseSize.sp, lineHeight = (baseSize * 1.1f).sp,
            fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun TripAction(runtime: DashboardRuntime, modifier: Modifier = Modifier, compact: Boolean = false) {
    Button(onClick = { if (runtime.trip.running) runtime.endTrip() else runtime.startTrip() },
        enabled = !runtime.startingTrip, modifier = if (compact) modifier.heightIn(min = 48.dp) else modifier,
        contentPadding = if (compact) PaddingValues(horizontal = 12.dp, vertical = 4.dp) else ButtonDefaults.ContentPadding,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF285A8E), contentColor = primaryText)) {
        Text(when { runtime.startingTrip -> "Starting Trip…"; runtime.trip.running -> "End Trip"
            runtime.trip.started -> "Start New Trip"; else -> "Start Trip" })
    }
}

@Composable
private fun TripScreen(activity: ComponentActivity, runtime: DashboardRuntime) {
    val t = runtime.trip
    val clock = DateFormat.getDateFormat(activity)
    val time = DateFormat.getTimeFormat(activity)
    fun local(ms: Long?): String = ms?.takeIf { it > 0 }?.let { clock.format(Date(it)) + " " + time.format(Date(it)) } ?: "—"
    fun d(ms: Long) = if (t.started) duration(ms) else "—"
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TripSummary(t, wide)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TripAction(runtime, Modifier.weight(1f))
                Button(onClick = runtime::resetTrip, enabled = t.started && !t.running && !runtime.startingTrip,
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = surface, contentColor = primaryText)) {
                    Text("Reset Trip")
                }
            }
            if (runtime.tripNotice.isNotBlank()) Text(runtime.tripNotice, color = secondaryText, fontSize = 14.sp)
            DetailRow("Start Time", local(t.startUtcMs))
            DetailRow("End Time", local(t.endUtcMs))
            DetailRow("Moving Time", d(t.movingMs))
            DetailRow("Stop Time", d(t.stopMs))
            DetailRow("Total Idle Time", d(t.idleMs))
            MotionState.values().filter { it != MotionState.MOVING }.forEach { state -> DetailRow(state.label, d(t.duration(state))) }
            DetailRow("Disconnect Time", d(t.disconnectMs))
            DetailRow("Min Elevation", feet(t.minAltitudeM))
            DetailRow("Max Elevation", feet(t.maxAltitudeM))
            Text("ESS is estimated from zero speed, zero RPM, and actual neutral gear.",
                color = secondaryText, fontSize = 13.sp)
        }
    }
}

@Composable
private fun GaugeDetails(vehicle: BluetoothDashboardModel, now: Long) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Gauge Details", color = primaryText, fontSize = 23.sp)
        listOf(LiveField.COOLANT, LiveField.TRANSMISSION, LiveField.OIL, LiveField.VOLTAGE, LiveField.INTAKE, LiveField.LOAD,
            LiveField.THROTTLE, LiveField.RPM, LiveField.GEAR).forEach { field ->
            val reading = vehicle.readings[field]
            DetailRow(field.label, if (vehicle.number(field, now) != null) reading?.value ?: "—" else "—")
            if (!reading?.detail.isNullOrEmpty()) Text(reading?.detail.orEmpty(), color = secondaryText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun FaultScreen(vehicle: BluetoothDashboardModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = vehicle::requestFaultCodes, enabled = vehicle.connected && !vehicle.faultReading) {
            Text(if (vehicle.faultReading) "Reading Fault Codes…" else "Read Fault Codes")
        }
        if (!vehicle.connected) Text("Connect To OBD First.", color = secondaryText, fontSize = 14.sp)
        vehicle.faultCodes?.forEach { (label, codes) ->
            DetailRow(label, when { codes == null -> "No Valid Reply"; codes.isEmpty() -> "None Reported"; else -> codes.joinToString(", ") })
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().instrumentTile().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = secondaryText, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = primaryText, fontSize = 15.sp, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}
