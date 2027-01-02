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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
private val gaugeBandThickness = 18.dp
private val tileShape = RoundedCornerShape(10.dp)
private val pages = listOf("Dashboard", "Trip", "Data", "FaultCodes", "Logs")
private val menuPages = listOf("OBD Connection", "Sensors", "Fuel Data", "Off-Road Data", "Settings")

private fun Modifier.instrumentTile(): Modifier =
    background(surface, tileShape).border(1.dp, border, tileShape)

private fun fmt(pattern: String, vararg values: Any): String = String.format(Locale.US, pattern, *values)
private fun freshFix(sensors: DeviceSensorModel, now: Long): GpsFix? =
    sensors.fix?.takeIf {
        isFreshSample(it.elapsedNanos / 1_000_000L, uiObservationTime(now, SystemClock.elapsedRealtime()), 5000L)
    }
private fun BluetoothDashboardModel.number(field: LiveField, now: Long): Double? =
    readings[field].freshUiNumber(now, field.freshnessMs)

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
    var menuExpanded by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var localTime by remember { mutableStateOf(DateFormat.getTimeFormat(activity).format(Date())) }
    LaunchedEffect(activity) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            localTime = DateFormat.getTimeFormat(activity).format(Date())
            delay(500)
        }
    }
    val openConnection = { menuExpanded = false; page = "OBD Connection" }
    // Accept the legacy page name if Android restores a saved activity state.
    LaunchedEffect(page) {
        page = when (page) {
            "Diagnostics", "Vehicle Data" -> "OBD Connection"
            "Device Sensors" -> "Sensors"
            "Fault Codes" -> "FaultCodes"
            "Gauges" -> "Data"
            else -> page
        }
    }

    Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Jeep Dashboard", color = primaryText, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", color = secondaryText, fontSize = 12.sp)
            }
            ConnectionIndicator(vehicle, now, openConnection)
            Text(clockAndOutsideTemp(localTime, vehicle.number(LiveField.OUTSIDE, now)),
                Modifier.weight(1f).padding(end = 8.dp), color = primaryText, fontSize = 17.sp,
                textAlign = TextAlign.End)
            Box {
                OverflowMenuButton { menuExpanded = true }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false },
                    modifier = Modifier.background(surface)) {
                    menuPages.forEach { name ->
                        DropdownMenuItem(
                            text = { Text(name, color = if (page == name) accent else primaryText) },
                            onClick = { page = name; menuExpanded = false }
                        )
                    }
                }
            }
        }
        if (page in menuPages) {
            Text(page, color = primaryText, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp))
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (page) {
                "Dashboard" -> MainInstruments(vehicle, sensors, runtime, now)
                "Trip" -> TripScreen(activity, runtime)
                "Data", "Gauges" -> GaugeDetails(vehicle, runtime, now)
                "OBD Connection", "Vehicle Data", "Diagnostics" -> ObdConnectionScreen(vehicle, requestBluetooth)
                "Fuel Data" -> FuelDataScreen(vehicle, runtime, now)
                "Off-Road Data" -> OffRoadDataScreen(vehicle, now)
                "Sensors", "Device Sensors" -> DeviceSensorScreen(activity, sensors, requestLocation)
                "FaultCodes", "Fault Codes" -> FaultScreen(vehicle)
                "Settings" -> DashboardSettings(runtime)
                "Logs" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp)) {
                    TripRecordingsSection(activity, runtime)
                }
                else -> MainInstruments(vehicle, sensors, runtime, now)
            }
        }
        if (page == "Dashboard") {
            DashboardControls(vehicle, runtime, requestBluetooth, openConnection) { page = "Trip" }
        }
        Row(Modifier.fillMaxWidth().background(surface).padding(horizontal = 4.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            pages.forEach { name ->
                val selected = page == name
                val hasFault = name == "FaultCodes" && vehicle.hasFaultCodes
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .background(if (hasFault) zoneColor(GaugeZone.CAUTION) else if (selected) Color(0xFF20333E) else surface,
                        RoundedCornerShape(5.dp))
                    .clickable { menuExpanded = false; page = name }.padding(horizontal = 2.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center) {
                    Text(name, color = if (hasFault) background else if (selected) accent else secondaryText,
                        fontSize = 13.sp,
                        fontWeight = if (selected || hasFault) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun OverflowMenuButton(onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clickable(onClick = onClick).semantics { contentDescription = "More Options" },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) {
            for (i in -1..1) drawCircle(primaryText, radius = 2.dp.toPx(),
                center = Offset(center.x, center.y + i * 7.dp.toPx()))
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
    now: Long
) {
    val fix = freshFix(sensors, now)
    val speed = vehicle.number(LiveField.SPEED, now)
    val gear = vehicle.number(LiveField.GEAR, now)?.toInt()?.let(::gearLabel)
    val rpm = vehicle.number(LiveField.RPM, now)
    val observation = uiObservationTime(now, SystemClock.elapsedRealtime())
    val motion = vehicle.absMotion?.fresh(observation, 3500L)
    val angles = motion?.inclination?.takeIf {
        speed != null && speed in 0.0..JeepCalibration.MAX_INCLINATION_SPEED_MPH
    }
    val transfer = LiveField.TRANSFER_CASE.formatNumber(vehicle.number(LiveField.TRANSFER_CASE, now))
    var steeringMode by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val valueSize = if (wide) 50 else 34
        // The gauges use the entire available width. Short windows scroll
        // instead of shrinking the dials until their labels are unreadable.
        val fontScale = LocalDensity.current.fontScale
        val extra = (fontScale - 1f).coerceAtLeast(0f)
        val fitHeight = (if (wide) 750 else 680).dp + (extra * 280f).dp
        val fitDashboard = maxHeight >= fitHeight
        val inclineHeight = (if (wide) 120 else 100).dp + (extra * 85f).dp
        val shortWindowHeight = maxOf((if (wide) 180 else 152).dp + (extra * 70f).dp,
            minOf((maxWidth - 32.dp) / 2f, maxHeight * .50f))
        val columnModifier = if (fitDashboard) Modifier.fillMaxSize()
            else Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        Column(columnModifier.padding(horizontal = 12.dp, vertical = 3.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InstrumentValue("Speed", speed?.let { fmt("%.0f", it) } ?: "—", "mph", valueSize, wide,
                    Modifier.weight(1f).fillMaxHeight(),
                    secondaryValue = "Max: ${runtime.trip.maxSpeedMph.takeIf { runtime.trip.running }?.let { fmt("%.0f", it) } ?: "—"}")
                InstrumentValue(
                    if (steeringMode) "Steering Angle" else "Gear",
                    if (steeringMode) JeepCalibration.steeringDisplay(motion?.analog?.frontWheelDeg) else gear ?: "—",
                    if (steeringMode) "deg" else "",
                    if (steeringMode) (if (wide) 39 else 27) else valueSize, wide,
                    Modifier.weight(1f).fillMaxHeight(), secondaryValue = transfer,
                    onCycle = { steeringMode = !steeringMode }
                )
                InstrumentValue("Altitude", feet(fix?.altitudeM?.takeIf { it.isFinite() }),
                    "ft", if (wide) 44 else 29, wide, Modifier.weight(1f).fillMaxHeight(),
                    secondaryValue = "Max: ${feet(runtime.trip.maxAltitudeM.takeIf { runtime.trip.running })}")
            }
            Row(Modifier.fillMaxWidth().height(inclineHeight), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ABS-based low-speed estimate; never use the tablet's orientation.
                InclinationCard(runtime.inclineConfig.pitchSpec(), angles?.pitch, now, wide, Modifier.weight(1f).fillMaxHeight())
                InclinationCard(runtime.inclineConfig.rollSpec(), angles?.roll, now, wide, Modifier.weight(1f).fillMaxHeight())
            }
            val gridModifier = if (fitDashboard) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth()
            BoxWithConstraints(gridModifier, contentAlignment = Alignment.Center) {
                val gap = 8.dp
                val rowHeight = if (fitDashboard) minOf((maxWidth - gap) / 2f, (maxHeight - gap) / 2f)
                    .coerceAtLeast(1.dp) else shortWindowHeight
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        GaugeCard(GaugeSpec.COOLANT, vehicle.number(LiveField.COOLANT, now), rpm, now, wide,
                            Modifier.weight(1f).fillMaxHeight())
                        GaugeCard(GaugeSpec.TRANSMISSION, vehicle.number(LiveField.TRANSMISSION, now), rpm, now, wide,
                            Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        GaugeCard(GaugeSpec.OIL, vehicle.number(LiveField.OIL, now), rpm, now, wide,
                            Modifier.weight(1f).fillMaxHeight())
                        GaugeCard(GaugeSpec.VOLTAGE, vehicle.number(LiveField.VOLTAGE, now), rpm, now, wide,
                            Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            TripSummary(runtime.trip.takeIf { it.running } ?: TripSnapshot(), wide)
            if (runtime.tripNotice.isNotBlank()) Text(runtime.tripNotice, color = secondaryText, fontSize = 14.sp)
        }
    }
}

@Composable
private fun DashboardControls(
    vehicle: BluetoothDashboardModel, runtime: DashboardRuntime,
    requestBluetooth: () -> Unit, openConnection: () -> Unit, onTripEnded: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        TripAction(runtime, Modifier.weight(1f), compact = true, onTripEnded = onTripEnded)
    }
}

@Composable
private fun InstrumentValue(label: String, value: String, unit: String, size: Int, wide: Boolean, modifier: Modifier,
                            secondaryValue: String? = null, onCycle: (() -> Unit)? = null) {
    val click = if (onCycle == null) Modifier else Modifier.clickable(onClick = onCycle)
        .semantics { contentDescription = "$label; tap to cycle display" }
    // Reserve identical label, number and footer slots in all three tiles.
    // A two-line steering label never shifts the neighboring values.
    val density = LocalDensity.current
    val labelHeight = with(density) { (if (wide) 44 else 36).sp.toDp() }
    val valueHeight = with(density) { (if (wide) 57 else 40).sp.toDp() }
    val footerHeight = with(density) { (if (wide) 19 else 16).sp.toDp() }
    Column(modifier.instrumentTile().then(click)
        .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.fillMaxWidth().height(labelHeight), contentAlignment = Alignment.Center) {
            Text(parameterTitle(label, unit), color = primaryText, fontSize = (if (wide) 19 else 14).sp,
                lineHeight = (if (wide) 22 else 18).sp, maxLines = 2, textAlign = TextAlign.Center,
                modifier = Modifier.padding(end = if (onCycle == null) 0.dp else 14.dp))
            if (onCycle != null) CycleDisplayIcon(Modifier.align(Alignment.TopEnd).size(13.dp))
        }
        Box(Modifier.fillMaxWidth().height(valueHeight), contentAlignment = Alignment.Center) {
            Text(value, color = if (value.startsWith("—")) secondaryText else primaryText,
                fontSize = size.sp, lineHeight = (size * 1.1f).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(footerHeight), contentAlignment = Alignment.Center) {
            Text(secondaryValue.orEmpty(), color = secondaryText, fontSize = (if (wide) 14 else 11).sp,
                lineHeight = (if (wide) 17 else 14).sp, maxLines = 1, textAlign = TextAlign.Center)
        }
    }
}

/** Single clockwise refresh-style arrow. The whole tile is the click target. */
@Composable
private fun CycleDisplayIcon(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val ink = secondaryText.copy(alpha = .85f)
        drawArc(ink, startAngle = 0f, sweepAngle = 300f, useCenter = false,
            topLeft = Offset(w * .18f, h * .18f), size = Size(w * .64f, h * .64f),
            style = Stroke(width = 1.4.dp.toPx()))
        // Arrowhead at the upper-right end of the circular stroke.
        val head = Path().apply {
            moveTo(w * .84f, h * .12f)
            lineTo(w * .84f, h * .43f)
            lineTo(w * .54f, h * .43f)
            close()
        }
        drawPath(head, ink)
    }
}

private fun zoneColor(zone: GaugeZone): Color = when (zone) {
    GaugeZone.NEUTRAL -> Color(0xFF596674)
    GaugeZone.NORMAL -> Color(0xFF43BE7B)
    GaugeZone.CAUTION -> Color(0xFFE7BE44)
    GaugeZone.CRITICAL -> Color(0xFFED5256)
}

/** All reference zones remain visible even while no calibrated sensor is available.
 * No marker is drawn for an unknown reading. Leave the bottom 3 dp of the band clear.
 */
@Composable
private fun InclinationCard(spec: LinearGaugeSpec, value: Double?, now: Long, wide: Boolean, modifier: Modifier) {
    val zone = spec.zone(value)
    val numericSize = if (wide) 30f else 23f
    val numberSize = numericSize * zone.enlargement
    val color = when {
        value == null || !value.isFinite() -> secondaryText
        zone == GaugeZone.CAUTION || zone == GaugeZone.CRITICAL -> zoneColor(zone)
        else -> primaryText
    }
    val visibleColor = if (zone.numberVisible(now)) color else color.copy(alpha = 0f)
    val valueHeight = with(LocalDensity.current) { (numericSize * 1.15f * 1.15f).sp.toDp() }
    Column(modifier.instrumentTile().padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(parameterTitle(spec.label, "deg"), color = primaryText, fontSize = (if (wide) 19 else 14).sp,
            lineHeight = (if (wide) 22 else 18).sp, maxLines = 1)
        Canvas(Modifier.fillMaxWidth().weight(1f).semantics {
            contentDescription = "${spec.label} scale, minus ${spec.limit} to plus ${spec.limit} degrees"
        }) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = secondaryText.toArgb()
                textSize = (if (wide) 11 else 10).sp.toPx()
                textAlign = Paint.Align.CENTER
            }
            val inset = maxOf(5.dp.toPx(), paint.measureText("-${spec.limit}") / 2f + 1.dp.toPx())
            val trackWidth = (size.width - 2 * inset).coerceAtLeast(1f)
            fun x(v: Double): Float = inset + ((v.coerceIn(-spec.limit.toDouble(), spec.limit.toDouble()) +
                spec.limit) / (2 * spec.limit) * trackWidth).toFloat()
            val top = 1.dp.toPx()
            val bandHeight = gaugeBandThickness.toPx()
            for (band in spec.bands())
                drawRect(zoneColor(band.zone), Offset(x(band.lower), top), Size(x(band.upper) - x(band.lower), bandHeight))
            val ticksTop = top + bandHeight + 1.dp.toPx()
            val labelY = (ticksTop + 7.dp.toPx() - paint.ascent()).coerceAtMost(size.height - paint.descent())
            // Keep 2 degree ticks at all sizes. Omit intermediate numbers only
            // when their text cannot fit without colliding at small widths.
            val labelStep = if (trackWidth / (2 * spec.limit / 10f) >= paint.measureText("-40") + 2.dp.toPx()) 10 else 20
            for (n in -spec.limit..spec.limit step 2) {
                val major = n % 10 == 0
                drawLine(if (major) primaryText else secondaryText, Offset(x(n.toDouble()), ticksTop),
                    Offset(x(n.toDouble()), ticksTop + (if (major) 7 else 3).dp.toPx()),
                    strokeWidth = if (major) 1.3.dp.toPx() else 1.dp.toPx())
                val endClearance = (spec.limit - kotlin.math.abs(n)) * trackWidth / (2 * spec.limit)
                val label = n == -spec.limit || n == spec.limit || n == 0 ||
                    (n % labelStep == 0 && endClearance >= paint.measureText("-40") + 2.dp.toPx())
                if (label) drawContext.canvas.nativeCanvas.drawText(n.toString(), x(n.toDouble()), labelY, paint)
            }
            if (value != null && value.isFinite()) {
                val markerX = x(value)
                val markerBottom = top + bandHeight - 3.dp.toPx()
                drawRect(background, Offset(markerX - 4.dp.toPx(), 0f), Size(8.dp.toPx(), markerBottom))
                drawRect(primaryText, Offset(markerX - 3.dp.toPx(), 1.dp.toPx()),
                    Size(6.dp.toPx(), (markerBottom - 2.dp.toPx()).coerceAtLeast(1f)))
            }
        }
        Box(Modifier.height(valueHeight), contentAlignment = Alignment.Center) {
            Text(value?.takeIf { it.isFinite() }?.let { fmt("%+.1f", it) } ?: "—",
                color = visibleColor, fontSize = numberSize.sp, lineHeight = (numberSize * 1.05f).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun GaugeCard(spec: GaugeSpec, value: Double?, rpm: Double?, now: Long, wide: Boolean, modifier: Modifier) {
    val zone = spec.zone(value, rpm)
    val numberColor = if (value == null) secondaryText else if (zone.enlargement > 1f) zoneColor(zone) else primaryText
    val numberSize = (if (wide) 34f else 27f) * zone.enlargement
    val visibleColor = if (zone.numberVisible(now)) numberColor else numberColor.copy(alpha = 0f)
    Column(modifier.instrumentTile().padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(parameterTitle(spec.label, spec.unit), color = primaryText, fontSize = (if (wide) 19 else 14).sp,
            maxLines = 2, lineHeight = (if (wide) 22 else 16).sp, textAlign = TextAlign.Center)
        Canvas(Modifier.fillMaxWidth().weight(1f).semantics {
            contentDescription = "${spec.label} gauge, nominal ${spec.nominal} ${spec.unit}"
        }) {
            val labelSize = (if (wide) 14 else 12).sp.toPx()
            val bottomInset = maxOf(12.dp.toPx(), labelSize * .65f + 2.dp.toPx())
            val halfBand = gaugeBandThickness.toPx() / 2f
            val labelOffset = halfBand + 7.dp.toPx()
            val topInset = labelOffset + labelSize * .65f + 2.dp.toPx()
            val radius = minOf(size.width * .42f, size.width / 2f - halfBand - 2.dp.toPx(), size.height - topInset - bottomInset).coerceAtLeast(1f)
            val center = Offset(size.width / 2f, (size.height - bottomInset).coerceAtLeast(radius))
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
                    arcOrigin, arcSize, style = Stroke(gaugeBandThickness.toPx()))
            }
            fun tick(v: Double, major: Boolean) {
                val a = spec.angle(v)
                val outer = (radius - halfBand - 4.dp.toPx()).coerceAtLeast(0f)
                val inner = (outer - (if (major) 10.dp else 5.dp).toPx()).coerceAtLeast(0f)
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
                val p = at(spec.angle(major), radius + labelOffset)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = (if (major == spec.nominal) primaryText else secondaryText).toArgb()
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
                val tip = at(a, (radius - halfBand - 3.dp.toPx()).coerceAtLeast(1f))
                val r = at(a + 90, 4.5.dp.toPx())
                val tail = at(a + 180, 9.dp.toPx())
                val path = Path().apply { moveTo(l.x, l.y); lineTo(tip.x, tip.y); lineTo(r.x, r.y); lineTo(tail.x, tail.y); close() }
                drawPath(path, primaryText)
                drawCircle(primaryText, 5.5.dp.toPx(), center)
                drawCircle(background, 2.2.dp.toPx(), center)
            }
        }
        // Reserve room for the largest warning value so a warning never changes the tile geometry.
        val valueHeight = with(LocalDensity.current) { ((if (wide) 34f else 27f) * 1.15f * 1.15f).sp.toDp() }
        Row(Modifier.height(valueHeight), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.Top) {
            Text(value?.let { fmt(if (spec == GaugeSpec.VOLTAGE) "%.1f" else "%.0f", it) } ?: "—",
                color = visibleColor, fontSize = numberSize.sp, lineHeight = (numberSize * 1.05f).sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

private fun feet(m: Double?) = m?.let { fmt("%,.0f", it * 3.280839895) } ?: "—"
private fun miles(m: Double?) = m?.let { fmt("%.2f", it / 1609.344) } ?: "—"
private fun movingMph(trip: TripSnapshot) = trip.avgMovingMph?.let { fmt("%.1f", it) } ?: "—"

@Composable
private fun TripSummary(trip: TripSnapshot, wide: Boolean) {
    Column(Modifier.fillMaxWidth().instrumentTile().padding(7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Trip", color = primaryText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(when { trip.running -> "Recording"; trip.interrupted -> "Interrupted"; trip.started -> "Ended"; else -> "Not Started" },
                color = if (trip.running) available else secondaryText, fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TripValue(ParameterValue("Distance", "mi", miles(trip.distanceM)), wide, Modifier.weight(1f))
            TripValue(ParameterValue("Avg Moving Speed", "mph", movingMph(trip)), wide, Modifier.weight(1f))
            TripValue(ParameterValue("Elevation Gain", "ft", feet(trip.ascentM)), wide, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TripValue(elapsedParameter("Trip Time", trip.elapsedMs.takeIf { trip.started }), wide, Modifier.weight(1f))
            TripValue(elapsedParameter("Stop Time", trip.totalStopMs.takeIf { trip.started }), wide, Modifier.weight(1f))
            TripValue(ParameterValue("Elevation Loss", "ft", feet(trip.descentM)), wide, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TripValue(parameter: ParameterValue, wide: Boolean, modifier: Modifier) {
    Column(modifier.padding(horizontal = 3.dp, vertical = 1.dp), verticalArrangement = Arrangement.spacedBy(1.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(parameterTitle(parameter.label, parameter.unit), color = secondaryText, fontSize = (if (wide) 14 else 12).sp,
            lineHeight = (if (wide) 18 else 16).sp,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (wide) 18.dp else 32.dp), textAlign = TextAlign.Center)
        val baseSize = if (wide) 25 else 17
        Text(parameter.value, color = primaryText, fontSize = baseSize.sp, lineHeight = (baseSize * 1.1f).sp,
            fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    }
}

@Composable
private fun TripAction(runtime: DashboardRuntime, modifier: Modifier = Modifier, compact: Boolean = false,
                       onTripEnded: () -> Unit) {
    Button(onClick = {
        if (runtime.trip.running) {
            runtime.endTrip()
            if (!runtime.trip.running) onTripEnded()
        } else runtime.startTrip()
    },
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
    val dateFormat = DateFormat.getDateFormat(activity)
    val timeFormat = DateFormat.getTimeFormat(activity)
    fun localDate(ms: Long?): String = ms?.takeIf { it > 0 }?.let { dateFormat.format(Date(it)) } ?: "—"
    fun localTime(ms: Long?): String = ms?.takeIf { it > 0 }?.let { timeFormat.format(Date(it)) } ?: "—"
    fun d(label: String, ms: Long) = elapsedParameter(label, ms.takeIf { t.started })
    fun breakdown(label: String, ms: Long) = d(label, ms).copy(unit = "")
    val summary = listOf(
        ParameterValue("Distance", "mi", miles(t.distanceM)),
        d("Trip Time", t.elapsedMs),
        ParameterValue("Avg Moving Speed", "mph", movingMph(t)),
        ParameterValue("Max Speed", "mph", t.maxSpeedMph?.let { fmt("%.0f", it) } ?: "—")
    )
    val temperatures = listOf(
        ParameterValue("Min Outside Temp", "f", LiveField.OUTSIDE.formatNumber(t.minOutsideTempF)),
        ParameterValue("Max Outside Temp", "f", LiveField.OUTSIDE.formatNumber(t.maxOutsideTempF)),
        ParameterValue("Avg Outside Temp", "f", LiveField.OUTSIDE.formatNumber(t.avgOutsideTempF))
    )
    val transmissionTemperatures = listOf(
        ParameterValue("Min Trans Temp", "f", LiveField.TRANSMISSION.formatNumber(t.minTransmissionTempF)),
        ParameterValue("Max Trans Temp", "f", LiveField.TRANSMISSION.formatNumber(t.maxTransmissionTempF)),
        ParameterValue("Avg Trans Temp", "f", LiveField.TRANSMISSION.formatNumber(t.avgTransmissionTempF))
    )
    val start = listOf(
        ParameterValue("Start Date", "", localDate(t.startUtcMs)),
        ParameterValue("Start Time", "", localTime(t.startUtcMs))
    )
    val end = listOf(
        ParameterValue("End Date", "", localDate(t.endUtcMs.takeUnless { t.running })),
        ParameterValue("End Time", "", localTime(t.endUtcMs.takeUnless { t.running }))
    )
    val altitude = listOf(
        ParameterValue("Avg Elevation (Distance)", "ft", feet(t.avgAltitudeDistanceM)),
        ParameterValue("Avg Elevation (Time)", "ft", feet(t.avgAltitudeTimeM)),
        ParameterValue("Max Elevation", "ft", feet(t.maxAltitudeM)),
        ParameterValue("Min Elevation", "ft", feet(t.minAltitudeM)),
        ParameterValue("Elevation Gain", "ft", feet(t.ascentM)),
        ParameterValue("Elevation Loss", "ft", feet(t.descentM))
    )
    fun angle(value: Double?): String = value?.takeIf { it.isFinite() }?.let { fmt("%.1f", it) } ?: "—"
    val inclination = listOf(
        ParameterValue("Min Pitch", "deg", angle(t.minPitchDeg)),
        ParameterValue("Max Pitch", "deg", angle(t.maxPitchDeg)),
        ParameterValue("Min Roll", "deg", angle(t.minRollDeg)),
        ParameterValue("Max Roll", "deg", angle(t.maxRollDeg))
    )
    val states = listOf(
        elapsedParameter("Engine Run Time", t.engineRunningMs.takeIf { t.started }).copy(unit = ""),
        breakdown("Moving Time", t.movingMs),
        breakdown("Stop Time", t.totalStopMs),
        breakdown("Idle Time", t.idleMs),
        breakdown("Stop/Unknown Time", t.stopUnknownMs),
        breakdown("ESS Stop Time", t.duration(MotionState.ESS)),
        breakdown("Disconnect Time", t.disconnectMs)
    )
    val gearTimes = t.displayedGearMs()
    val gears = MovingGear.values().map { breakdown(it.label, gearTimes.getValue(it)) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Trip", color = primaryText, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text(when { t.running -> "Recording"; t.interrupted -> "Interrupted"; t.started -> "Ended"; else -> "Not Started" },
                    color = if (t.running) available else secondaryText, fontSize = 14.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                summary.forEach { TripValue(it, wide, Modifier.weight(1f)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                temperatures.forEach { TripTemperatureValue(it, wide, Modifier.weight(1f)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                transmissionTemperatures.forEach { TripTemperatureValue(it, wide, Modifier.weight(1f)) }
            }
            TripDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.weight(1f)) { TripSection("", start, wide) }
                Column(Modifier.weight(1f)) { TripSection("", end, wide) }
            }
            TripDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.weight(1f)) { TripSection("Elevation", altitude, wide) }
                Column(Modifier.weight(1f)) { TripSection("Inclination", inclination, wide) }
            }
            TripDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(Modifier.weight(1f)) { TripSection("Time Breakdown", states, wide) }
                Column(Modifier.weight(1f)) { TripSection("Moving Time By Gear", gears, wide) }
            }
            if (runtime.tripNotice.isNotBlank()) Text(runtime.tripNotice, color = secondaryText, fontSize = 14.sp)
        }
    }
}

@Composable
private fun TripTemperatureValue(parameter: ParameterValue, wide: Boolean, modifier: Modifier) {
    Column(modifier.padding(horizontal = 3.dp), verticalArrangement = Arrangement.spacedBy(1.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(parameterTitle(parameter.label, parameter.unit), color = secondaryText,
            fontSize = (if (wide) 13 else 11).sp, lineHeight = (if (wide) 16 else 14).sp,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (wide) 16.dp else 28.dp),
            textAlign = TextAlign.Center)
        Text(parameter.value, color = secondaryText, fontSize = (if (wide) 18 else 15).sp,
            fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center)
    }
}

@Composable
private fun TripDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(border))
}

@Composable
private fun TripSection(title: String, entries: List<ParameterValue>, wide: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        if (title.isNotEmpty()) Text(title, color = primaryText, fontSize = (if (wide) 19 else 17).sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
        for (parameter in entries) {
            Row(Modifier.fillMaxWidth().heightIn(min = if (wide) 36.dp else 28.dp).padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(parameterTitle(parameter.label, parameter.unit), Modifier.weight(1.75f),
                    color = secondaryText, fontSize = (if (wide) 16 else 14).sp,
                    lineHeight = (if (wide) 19 else 17).sp)
                Text(parameter.value, Modifier.weight(1f), color = primaryText,
                    fontSize = (if (wide) 17 else 15).sp, lineHeight = (if (wide) 20 else 18).sp,
                    textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun OffRoadDataScreen(vehicle: BluetoothDashboardModel, now: Long) {
    val observation = uiObservationTime(now, SystemClock.elapsedRealtime())
    val motion = vehicle.absMotion?.fresh(observation, 3500L)
    val analog = motion?.analog
    val offsets = vehicle.absOffsets?.fresh(observation, 25_000L)
    val speed = vehicle.number(LiveField.SPEED, now)
    val angles = motion?.inclination?.takeIf {
        speed != null && speed in 0.0..JeepCalibration.MAX_INCLINATION_SPEED_MPH
    }
    val transfer = LiveField.TRANSFER_CASE.formatNumber(vehicle.number(LiveField.TRANSFER_CASE, now))
    fun parameter(label: String, unit: String, number: Double?, decimals: Int = 2) =
        ParameterValue(label, unit, displayDecimal(number, decimals))
    val wide = LocalDensity.current.fontScale <= 1.2f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TripSection("Drivetrain", listOf(
            ParameterValue("Transfer Case", "", transfer),
            ParameterValue("Low Range Ratio", "", LiveField.LOW_RANGE_RATIO.formatNumber(vehicle.number(LiveField.LOW_RANGE_RATIO, now))),
            ParameterValue("Steering Angle Est.", "deg", JeepCalibration.steeringDisplay(analog?.frontWheelDeg)),
            parameter("Steering Wheel Angle", "deg", analog?.steeringWheelDeg, 1),
            ParameterValue("Steering Raw", "", analog?.steeringRaw?.toString() ?: "—")
        ), wide)
        TripSection("Inclination Estimates", listOf(
            parameter("Pitch Est.", "deg", angles?.pitch, 1),
            parameter("Roll Est.", "deg", angles?.roll, 1)
        ), wide)
        Text("Uncalibrated; displayed only at 0–3 mph. Not a vehicle stability limit.",
            color = secondaryText, fontSize = 12.sp)
        TripSection("ABS Analog Data", listOf(
            parameter("Longitudinal Acceleration", "m/s²", analog?.longitudinalMps2),
            parameter("Lateral Acceleration", "m/s²", analog?.lateralMps2),
            parameter("Yaw Rate", "deg/s", analog?.yawDegPerSecond),
            ParameterValue("Longitudinal Raw", "", analog?.longitudinalRaw?.toString() ?: "—"),
            ParameterValue("Lateral Raw", "", analog?.lateralRaw?.toString() ?: "—"),
            ParameterValue("Yaw Raw", "", analog?.yawRaw?.toString() ?: "—")
        ), wide)
        TripSection("ABS Sensor Offsets", listOf(
            parameter("Longitudinal Offset", "m/s²", offsets?.longitudinalMps2),
            parameter("Lateral Offset", "m/s²", offsets?.lateralMps2),
            parameter("Yaw Rate Offset", "deg/s", offsets?.yawDegPerSecond)
        ), wide)
        TripSection("Outside Temperature", listOf(
            parameter("IPC Outside Temp", "f", vehicle.number(LiveField.OUTSIDE, now), 0),
            parameter("PCM Outside Temp", "f", vehicle.number(LiveField.PCM_OUTSIDE, now), 0)
        ), wide)
        if (vehicle.absAnalogDetail.isNotBlank()) Text("ABS: ${vehicle.absAnalogDetail}", color = secondaryText, fontSize = 12.sp)
        if (vehicle.absOffsetsDetail.isNotBlank()) Text("ABS Offsets: ${vehicle.absOffsetsDetail}", color = secondaryText, fontSize = 12.sp)
    }
}

@Composable
private fun GaugeDetails(vehicle: BluetoothDashboardModel, runtime: DashboardRuntime, now: Long) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        // Fit the target tablet and ordinary portrait phones without scrolling.
        // Provide an accessibility fallback only for unusually short windows or enlarged system text.
        val compact = maxWidth < 480.dp || maxHeight < 690.dp
        val useScroll = maxHeight < (if (compact) 620 * fontScale else 695 * fontScale).dp
        val body = if (useScroll) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
        val size = if (compact) 12 else 15
        val rowPadding = if (compact) 4 else 6
        val torque = calculatedEngineTorque(vehicle.number(LiveField.ACTUAL_TORQUE, now),
            vehicle.number(LiveField.REFERENCE_TORQUE, now))
        val horsepower = calculatedHorsepower(torque, vehicle.number(LiveField.RPM, now))
        Column(body.padding(horizontal = 12.dp, vertical = 5.dp)) {
            Text(if (runtime.trip.running) "Min/Max: Current Trip" else if (runtime.trip.started) "Min/Max: Last Trip" else "Start Trip To Record Min/Max",
                color = secondaryText, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            GaugeTableRow("Parameter", "Current", "Min", "Max", size, rowPadding, heading = true)
            DataSectionHeading("Vehicle Gauges", size)
            for (field in listOf(LiveField.COOLANT, LiveField.TRANSMISSION, LiveField.OIL, LiveField.VOLTAGE)) {
                GaugeFieldRow(field, field.label, vehicle, runtime, now, size, rowPadding)
            }
            DataSectionHeading("Engine Performance", size)
            for (field in listOf(LiveField.RPM, LiveField.LOAD, LiveField.THROTTLE, LiveField.RELATIVE_THROTTLE, LiveField.ACTUAL_TORQUE)) {
                val label = when (field) {
                    LiveField.RPM -> "Engine RPM"
                    LiveField.ACTUAL_TORQUE -> "Engine Torque"
                    else -> field.label
                }
                GaugeFieldRow(field, label, vehicle, runtime, now, size, rowPadding)
            }
            for ((metric, value) in listOf(CalculatedPerformance.TORQUE to torque, CalculatedPerformance.HORSEPOWER to horsepower)) {
                val range = runtime.calculatedExtrema[metric]
                GaugeTableRow(metric.label, displayDecimal(value, 0), displayDecimal(range?.minimum, 0),
                    displayDecimal(range?.maximum, 0), size, rowPadding, unit = metric.unit)
            }
            GaugeFieldRow(LiveField.IGNITION_TIMING, LiveField.IGNITION_TIMING.label,
                vehicle, runtime, now, size, rowPadding)
            val time = elapsedParameter("Engine Runtime", vehicle.number(LiveField.ENGINE_RUNTIME, now)?.let { (it * 1000L).toLong() })
            GaugeTableRow(time.label, time.value, "", "", size, rowPadding, unit = time.unit)
            DataSectionHeading("Air Intake", size)
            for (field in listOf(LiveField.OUTSIDE, LiveField.INTAKE, LiveField.BAROMETRIC_PRESSURE, LiveField.MANIFOLD_PRESSURE)) {
                GaugeFieldRow(field, if (field == LiveField.OUTSIDE) "Outside Air Temp" else field.label,
                    vehicle, runtime, now, size, rowPadding)
            }
        }
    }
}

@Composable
private fun DataSectionHeading(label: String, size: Int) {
    Text(label, color = primaryText, fontSize = (size + 2).sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.fillMaxWidth().padding(top = 7.dp, bottom = 2.dp))
}

@Composable
private fun GaugeFieldRow(field: LiveField, label: String, vehicle: BluetoothDashboardModel,
                          runtime: DashboardRuntime, now: Long, size: Int, rowPadding: Int) {
    val range = runtime.gaugeExtrema[field]
    GaugeTableRow(label, field.formatNumber(vehicle.number(field, now)),
        field.formatNumber(range?.minimum), field.formatNumber(range?.maximum), size, rowPadding, unit = field.unit)
}

@Composable
private fun GaugeTableRow(label: String, current: String, minimum: String, maximum: String,
                          size: Int, rowPadding: Int, heading: Boolean = false, unit: String = "") {
    val weight = if (heading) FontWeight.Bold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().padding(vertical = rowPadding.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(parameterTitle(if (heading) label else "  $label", unit), Modifier.weight(2.9f),
            color = if (heading) primaryText else secondaryText, fontSize = size.sp,
            lineHeight = (size + 3).sp)
        for (v in listOf(current, minimum, maximum)) {
            Text(v, Modifier.weight(1f), color = primaryText, fontSize = size.sp,
                fontWeight = weight, textAlign = TextAlign.End, maxLines = 1)
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(border))
}

private fun displayDecimal(value: Double?, places: Int): String =
    value?.takeIf { it.isFinite() }?.let { fmt("%.${places}f", it) } ?: "—"

@Composable
private fun FuelDataScreen(vehicle: BluetoothDashboardModel, runtime: DashboardRuntime, now: Long) {
    val level = vehicle.number(LiveField.FUEL_LEVEL, now)
    val rate = vehicle.number(LiveField.FUEL_RATE, now)
    val fuel = runtime.fuelTrip
    val data = listOf(
        ParameterValue("Fuel Level", "%", displayDecimal(level, 1)),
        ParameterValue("Fuel Remaining", "gal", displayDecimal(estimatedFuelRemaining(runtime.fuelTankCapacityGal, level), 1)),
        ParameterValue("Fuel Rate", "gal/hr", displayDecimal(rate, 2)),
        ParameterValue("Instant Fuel Economy", "mpg", displayDecimal(instantFuelEconomy(vehicle.number(LiveField.SPEED, now), rate), 1)),
        ParameterValue("Avg Fuel Economy", "mpg", displayDecimal(fuel.avgMpg, 1)),
        ParameterValue("Fuel Used", "gal", displayDecimal(fuel.usedGal, 2)),
        ParameterValue("Fuel Used While Idling", "gal", displayDecimal(fuel.idleGal, 2)),
        ParameterValue("Fuel Pressure", "psi", displayDecimal(vehicle.number(LiveField.FUEL_PRESSURE, now), 1))
    )
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
        for (parameter in data) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(parameterTitle(parameter.label, parameter.unit), color = secondaryText,
                    fontSize = 17.sp, modifier = Modifier.weight(3f))
                Text(parameter.value, color = primaryText, fontSize = 19.sp,
                    fontWeight = FontWeight.Medium, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
            }
            TripDivider()
        }
        if (fuel.hasGaps) Text("Fuel Totals And Avg MPG Use Available Data Only.",
            color = secondaryText, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun FaultScreen(vehicle: BluetoothDashboardModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = vehicle::requestFaultCodes, enabled = vehicle.connected && !vehicle.faultReading) {
            Text(if (vehicle.faultReading) "Reading Fault Codes…" else "Read Fault Codes")
        }
        if (!vehicle.connected) Text("Connect To OBD First.", color = secondaryText, fontSize = 14.sp)
        if (vehicle.faultReadIncomplete) Text("Some modules did not reply. Previous reported codes are retained.",
            color = secondaryText, fontSize = 13.sp)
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
