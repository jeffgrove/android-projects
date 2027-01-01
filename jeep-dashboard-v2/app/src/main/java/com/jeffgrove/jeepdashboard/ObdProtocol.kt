package com.jeffgrove.jeepdashboard

import java.util.Locale

/** Dashboard values; PID null denotes a verified V1 read-only DID. */
enum class LiveField(
    val label: String,
    val pid: Int?,
    val dataBytes: Int,
    val intervalMs: Long
) {
    SPEED("Vehicle Speed", 0x0D, 1, 1000),
    RPM("Engine Speed", 0x0C, 2, 1000),
    GEAR("Gear", null, 1, 1000),
    COOLANT("Coolant Temp", 0x05, 1, 2500),
    INTAKE("Intake Air Temp", 0x0F, 1, 2500),
    OUTSIDE("Outside Temp", 0x46, 1, 10000),
    LOAD("Engine Load", 0x04, 1, 1000),
    THROTTLE("Absolute Throttle", 0x11, 1, 1000),
    VOLTAGE("Battery Voltage", 0x42, 2, 10000),
    TRANSMISSION("Transmission Temp", null, 1, 5000),
    OIL("Oil Pressure", null, 1, 1500);

    fun numeric(raw: Int): Double = when (this) {
        RPM -> raw / 4.0
        SPEED -> raw / 1.609344
        COOLANT, INTAKE, OUTSIDE, TRANSMISSION -> raw * 1.8 - 40
        LOAD, THROTTLE -> raw * 100.0 / 255
        VOLTAGE -> raw / 1000.0
        GEAR -> (raw and 0xF).toDouble()
        OIL -> raw * 29.0 / 50.0
    }

    val unit: String
        get() = when (this) {
            SPEED -> "mph"
            RPM -> "rpm"
            COOLANT, INTAKE, OUTSIDE, TRANSMISSION -> "f"
            LOAD, THROTTLE -> "%"
            VOLTAGE -> "v"
            OIL -> "psi"
            GEAR -> ""
        }

    fun formatNumber(value: Double?): String {
        if (value == null || !value.isFinite()) return "—"
        if (this == GEAR) return gearLabel(value.toInt()) ?: "—"
        val format = when (this) {
            SPEED, LOAD, THROTTLE -> "%.1f"
            VOLTAGE -> "%.2f"
            else -> "%.0f"
        }
        return String.format(Locale.US, format, value)
    }

    fun format(raw: Int): String = formatNumber(numeric(raw))
}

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
