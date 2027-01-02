package com.jeffgrove.jeepdashboard

import java.util.Locale

/** Dashboard values; PID null denotes a read-only UDS DID. */
enum class LiveField(
    val label: String,
    val pid: Int?,
    val dataBytes: Int,
    val intervalMs: Long,
    val logOnlyColumn: String? = null
) {
    SPEED("Vehicle Speed", 0x0D, 1, 1000),
    RPM("Engine Speed", 0x0C, 2, 1000),
    GEAR("Gear", null, 1, 1000),
    COOLANT("Coolant Temp", 0x05, 1, 2500),
    INTAKE("Intake Air Temp", 0x0F, 1, 2500),
    OUTSIDE("Outside Temp", null, 5, 10000),
    TRANSFER_CASE("Transfer Case", null, 1, 1500),
    LOW_RANGE_RATIO("Low Range Ratio", null, 2, 30_000),
    LOAD("Engine Load", 0x04, 1, 1000),
    THROTTLE("Absolute Throttle", 0x11, 1, 1000),
    VOLTAGE("Battery Voltage", 0x42, 2, 10000),
    TRANSMISSION("Transmission Temp", null, 1, 5000),
    OIL("Oil Pressure", null, 1, 1500),
    RELATIVE_THROTTLE("Relative Throttle", 0x45, 1, 1000),

    // Standard PID telemetry; supported readings may also appear on the Data
    // or Fuel Data page.
    OIL_TEMP("Engine Oil Temp", 0x5C, 1, 30_000, "engine_oil_temp_f"),
    FUEL_LEVEL("Fuel Level", 0x2F, 1, 30_000, "fuel_level_pct"),
    FUEL_RATE("Fuel Rate", 0x5E, 2, 1000, "fuel_rate_gal_per_hr"),
    ENGINE_RUNTIME("Engine Runtime", 0x1F, 2, 1000, "engine_runtime_s"),
    ACCELERATOR_PEDAL("Relative Accelerator Pedal Position", 0x5A, 1, 30_000, "relative_accelerator_pedal_pct"),
    ACTUAL_TORQUE("Actual Engine Torque", 0x62, 1, 1000, "actual_engine_torque_pct"),
    REQUESTED_TORQUE("Requested Engine Torque", 0x61, 1, 30_000, "requested_engine_torque_pct"),
    REFERENCE_TORQUE("Reference Engine Torque", 0x63, 2, 30_000, "reference_engine_torque_lb_ft"),
    BAROMETRIC_PRESSURE("Barometric Pressure", 0x33, 1, 30_000, "barometric_pressure_psi"),
    MANIFOLD_PRESSURE("Intake Manifold Pressure", 0x0B, 1, 30_000, "intake_manifold_pressure_psi"),
    IGNITION_TIMING("Ignition Timing Advance", 0x0E, 1, 30_000, "ignition_timing_advance_deg"),
    FUEL_PRESSURE("Fuel Pressure", 0x0A, 1, 30_000, "fuel_pressure_psi"),
    SHORT_FUEL_TRIM_1("Short-Term Fuel Trim Bank 1", 0x06, 1, 30_000, "short_term_fuel_trim_bank1_pct"),
    SHORT_FUEL_TRIM_2("Short-Term Fuel Trim Bank 2", 0x08, 1, 30_000, "short_term_fuel_trim_bank2_pct"),
    LONG_FUEL_TRIM_1("Long-Term Fuel Trim Bank 1", 0x07, 1, 30_000, "long_term_fuel_trim_bank1_pct"),
    LONG_FUEL_TRIM_2("Long-Term Fuel Trim Bank 2", 0x09, 1, 30_000, "long_term_fuel_trim_bank2_pct"),
    CATALYST_TEMP_1("Catalyst Temp Bank 1", 0x3C, 2, 30_000, "catalyst_temp_bank1_sensor1_f"),
    CATALYST_TEMP_2("Catalyst Temp Bank 2", 0x3D, 2, 30_000, "catalyst_temp_bank2_sensor1_f"),
    PCM_OUTSIDE("PCM Outside Temp", 0x46, 1, 30_000, "pcm_outside_air_temp_f");

    val logOnly: Boolean get() = logOnlyColumn != null
    val backgroundPoll: Boolean get() = logOnly && intervalMs > 1000L
    val freshnessMs: Long get() = when (this) {
        SPEED, RPM, GEAR, TRANSFER_CASE, ENGINE_RUNTIME -> 3500L
        FUEL_RATE, ACTUAL_TORQUE -> 2500L
        else -> intervalMs + 5000L
    }

    fun numeric(raw: Int): Double = when (this) {
        RPM -> raw / 4.0
        SPEED -> raw / 1.609344
        COOLANT, INTAKE, PCM_OUTSIDE, TRANSMISSION, OIL_TEMP -> raw * 1.8 - 40
        OUTSIDE -> raw - 40.0 // IPC AMB_TEMP_AVG_F, provisional
        TRANSFER_CASE -> raw.toDouble()
        LOW_RANGE_RATIO -> raw / 1000.0
        LOAD, THROTTLE, RELATIVE_THROTTLE, FUEL_LEVEL, ACCELERATOR_PEDAL -> raw * 100.0 / 255
        FUEL_RATE -> raw * 0.05 / 3.785411784 // liters/hour to US gallons/hour
        ENGINE_RUNTIME -> raw.toDouble()
        ACTUAL_TORQUE, REQUESTED_TORQUE -> raw - 125.0
        REFERENCE_TORQUE -> raw * 0.737562149277 // N·m to lb-ft
        BAROMETRIC_PRESSURE, MANIFOLD_PRESSURE -> raw * 0.14503773773 // kPa to psi
        FUEL_PRESSURE -> raw * 3.0 * 0.14503773773
        IGNITION_TIMING -> raw / 2.0 - 64
        SHORT_FUEL_TRIM_1, SHORT_FUEL_TRIM_2, LONG_FUEL_TRIM_1, LONG_FUEL_TRIM_2 -> (raw - 128) * 100.0 / 128
        CATALYST_TEMP_1, CATALYST_TEMP_2 -> raw * 0.18 - 40
        VOLTAGE -> raw / 1000.0
        GEAR -> (raw and 0xF).toDouble()
        OIL -> raw * 29.0 / 50.0
    }

    val unit: String
        get() = when (this) {
            SPEED -> "mph"
            RPM -> "rpm"
            COOLANT, INTAKE, OUTSIDE, PCM_OUTSIDE, TRANSMISSION, OIL_TEMP, CATALYST_TEMP_1, CATALYST_TEMP_2 -> "f"
            LOAD, THROTTLE, RELATIVE_THROTTLE, FUEL_LEVEL, ACCELERATOR_PEDAL,
            ACTUAL_TORQUE, REQUESTED_TORQUE, SHORT_FUEL_TRIM_1, SHORT_FUEL_TRIM_2,
            LONG_FUEL_TRIM_1, LONG_FUEL_TRIM_2 -> "%"
            FUEL_RATE -> "gal/hr"
            ENGINE_RUNTIME -> "s"
            REFERENCE_TORQUE -> "lb-ft"
            BAROMETRIC_PRESSURE, MANIFOLD_PRESSURE, FUEL_PRESSURE -> "psi"
            IGNITION_TIMING -> "deg"
            VOLTAGE -> "v"
            OIL -> "psi"
            GEAR, TRANSFER_CASE, LOW_RANGE_RATIO -> ""
        }

    fun formatNumber(value: Double?): String {
        if (value == null || !value.isFinite()) return "—"
        if (this == GEAR) return gearLabel(value.toInt()) ?: "—"
        if (this == TRANSFER_CASE) return transferCaseLabel(value.toInt())
        val format = when (this) {
            LOW_RANGE_RATIO -> "%.3f"
            SPEED, LOAD, THROTTLE, RELATIVE_THROTTLE, VOLTAGE, BAROMETRIC_PRESSURE, MANIFOLD_PRESSURE, IGNITION_TIMING -> "%.1f"
            else -> "%.0f"
        }
        return String.format(Locale.US, format, value)
    }

    fun format(raw: Int): String = formatNumber(numeric(raw))
}

// Additional standard PIDs with named TSV columns; export order is independent
// of this polling list and is defined by TripLogSchema.
val logOnlyFields: List<LiveField> = LiveField.values().filter { it.logOnly }

fun gearLabel(code: Int): String? = when (code) {
    0 -> "N"
    in 1..8 -> code.toString()
    11 -> "R"
    13 -> "P"
    else -> null
}

data class TransmissionReply(val raw: Int? = null, val negativeCode: Int? = null) {
    val explicitlyRejected: Boolean
        get() = negativeCode != null && negativeCode in setOf(0x11, 0x12, 0x31, 0x33, 0x7E, 0x7F)
}

/** Parser for the headered 11-bit ISO-TP format used by Jeep Dashboard V1. */
object ObdProtocol {
    const val PCM = 0x7E8
    const val TCM = 0x7E9

    private data class Frame(val ecu: Int, val bytes: List<Int>)

    private fun frame(line: String): Frame? {
        val hex = line.trim().uppercase(Locale.US)
            .removePrefix("SEARCHING...")
            .filterNot { it.isWhitespace() }
        // 3 hex digits for CAN ID, followed by 1..8 data bytes.
        if (hex.length !in 5..19 || (hex.length - 3) % 2 != 0 ||
            hex.any { it !in "0123456789ABCDEF" }) return null
        val ecu = hex.substring(0, 3).toInt(16)
        if (ecu > 0x7FF) return null
        return Frame(ecu, hex.substring(3).chunked(2).map { it.toInt(16) })
    }

    /** Return only complete, correctly sequenced messages from the requested ECU. */
    fun payloads(reply: String, ecu: Int): List<List<Int>> {
        val messages = mutableListOf<List<Int>>()
        var assembled = mutableListOf<Int>()
        var total = 0
        var sequence = 1
        for (line in reply.lineSequence()) {
            val f = frame(line) ?: continue
            if (f.ecu != ecu) continue
            val b = f.bytes
            when (b[0] shr 4) {
                0 -> {
                    total = 0
                    assembled.clear()
                    val n = b[0] and 0xF
                    if (n in 1..7 && b.size >= n + 1) {
                        messages.add(b.subList(1, n + 1).toList())
                    }
                }
                1 -> {
                    total = 0
                    assembled.clear()
                    if (b.size != 8) continue
                    val n = ((b[0] and 0xF) shl 8) or b[1]
                    if (n !in 8..256) continue
                    total = n
                    assembled.addAll(b.drop(2))
                    sequence = 1
                }
                2 -> {
                    if (total == 0) continue
                    if ((b[0] and 0xF) != sequence || b.size < 2) {
                        total = 0
                        assembled.clear()
                        continue
                    }
                    val needed = total - assembled.size
                    if (b.size - 1 < minOf(needed, 7)) {
                        total = 0
                        assembled.clear()
                        continue
                    }
                    assembled.addAll(b.drop(1).take(needed))
                    sequence = (sequence + 1) and 0xF
                    if (assembled.size == total) {
                        messages.add(assembled.toList())
                        total = 0
                        assembled.clear()
                    }
                }
                else -> Unit
            }
        }
        return messages
    }

    fun standardData(reply: String, pid: Int, count: Int): List<Int>? =
        payloads(reply, PCM).firstOrNull {
            it.size == count + 2 && it[0] == 0x41 && it[1] == pid
        }?.drop(2)

    fun unsigned(data: List<Int>): Int = data.fold(0) { acc, byte -> (acc shl 8) or byte }

    /** A bit set at index 31 announces base+1; bit 0 announces base+32. */
    fun supportedPids(reply: String, base: Int): Set<Int>? {
        val data = standardData(reply, base, 4) ?: return null
        val mask = unsigned(data)
        return (1..32).filter { mask and (1 shl (32 - it)) != 0 }
            .map { base + it }.toSet()
    }

    /** Strict block length, ECU, service and identifier checks. */
    fun jeepBlock(reply: String, did: JeepDid): DidBlockReply {
        var negative: Int? = null
        for (p in payloads(reply, did.responseId)) {
            if (p.size == 3 && p[0] == 0x7F && p[1] == 0x22) {
                negative = p[2]
                if (negative != 0x78) return DidBlockReply(negativeCode = negative)
            }
            if (p.size == did.dataLength + 3 && p[0] == 0x62 &&
                p[1] == (did.identifier shr 8) && p[2] == (did.identifier and 0xFF)) {
                return DidBlockReply(data = p.drop(3))
            }
        }
        return DidBlockReply(negativeCode = negative)
    }

    fun jeepScalar(reply: String, did: JeepDid): TransmissionReply {
        val block = jeepBlock(reply, did)
        val data = block.data ?: return TransmissionReply(negativeCode = block.negativeCode)
        val raw = when (did) {
            JeepDid.OUTSIDE -> data[1].takeIf { it != 0xFF }
            JeepDid.TRANSFER_STATUS -> data[0].takeIf { it != 0xFF }
            JeepDid.LOW_RANGE_RATIO -> unsigned(data).takeIf { it in 1..0xFFFE }
            else -> error("Not a scalar DID")
        }
        return TransmissionReply(raw)
    }

    /** V1 read-only DIDs, with replies validated against ECU and identifier. */
    fun transmission(reply: String): TransmissionReply = did(reply, TCM, 0x04FE) {
        it != 0xFF && it * 1.8 - 40 <= 350
    }

    fun gear(reply: String): TransmissionReply = did(reply, TCM, 0x5503) {
        it != 0xFF && gearLabel(it and 0xF) != null
    }

    fun oil(reply: String): TransmissionReply = did(reply, PCM, 0x022A) { it != 0xFF }

    private fun did(reply: String, ecu: Int, identifier: Int, valid: (Int) -> Boolean): TransmissionReply {
        var negative: Int? = null
        for (p in payloads(reply, ecu)) {
            if (p.size >= 3 && p[0] == 0x7F && p[1] == 0x22) {
                negative = p[2]
                if (negative != 0x78) return TransmissionReply(negativeCode = negative)
            }
            if (p.size >= 4 && p[0] == 0x62 && p[1] == (identifier shr 8) && p[2] == (identifier and 0xFF)) {
                return TransmissionReply(raw = p[3].takeIf(valid))
            }
        }
        return TransmissionReply(negativeCode = negative)
    }

    /** Mode 03/07, ISO 15765: count byte followed by two-byte DTCs. Null = no valid reply. */
    fun faultCodes(reply: String, ecu: Int, mode: Int): List<String>? {
        val p = payloads(reply, ecu).firstOrNull { it.size >= 2 && it[0] == mode + 0x40 } ?: return null
        val count = p[1]
        if (p.size != 2 + count * 2) return null
        val codes = (0 until count).map { i ->
            val a = p[2 + i * 2]
            val b = p[3 + i * 2]
            if (a == 0 && b == 0) return null
            String.format(Locale.US, "%c%01X%01X%02X",
                "PCBU"[a shr 6], (a shr 4) and 3, a and 15, b)
        }
        return codes.takeIf { it.distinct().size == it.size }
    }
}

/** A missing reply does not clear a previously observed trouble code. Only a
 * valid reply for that specific module and mode can replace its prior result. */
fun mergeFaultCodes(
    previous: Map<String, List<String>?>,
    observed: Map<String, List<String>?>
): Map<String, List<String>?> {
    val merged = previous.toMutableMap()
    for ((module, codes) in observed) {
        if (codes != null || module !in merged) merged[module] = codes
    }
    return merged.toMap()
}
