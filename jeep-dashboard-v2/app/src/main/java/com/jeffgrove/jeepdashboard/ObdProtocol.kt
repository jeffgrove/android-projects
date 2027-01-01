package com.jeffgrove.jeepdashboard

import java.util.Locale

/** Dashboard values; PID null denotes the V1 transmission-temperature DID. */
enum class LiveField(
    val label: String,
    val pid: Int?,
    val dataBytes: Int,
    val intervalMs: Long
) {
    RPM("Engine RPM", 0x0C, 2, 1000),
    SPEED("Vehicle speed", 0x0D, 1, 1000),
    COOLANT("Coolant temperature", 0x05, 1, 2500),
    INTAKE("Intake air temperature", 0x0F, 1, 2500),
    LOAD("Engine load", 0x04, 1, 1000),
    THROTTLE("Absolute throttle", 0x11, 1, 1000),
    VOLTAGE("Control module voltage", 0x42, 2, 10000),
    TRANSMISSION("Transmission temperature", null, 1, 5000);

    fun numeric(raw: Int): Double = when (this) {
        RPM -> raw / 4.0
        SPEED -> raw / 1.609344
        COOLANT, INTAKE, TRANSMISSION -> raw * 1.8 - 40
        LOAD, THROTTLE -> raw * 100.0 / 255
        VOLTAGE -> raw / 1000.0
    }

    fun format(raw: Int): String {
        val value = numeric(raw)
        val format = when (this) {
            RPM -> "%.0f rpm"
            SPEED -> "%.1f mph"
            COOLANT, INTAKE, TRANSMISSION -> "%.0f °F"
            LOAD, THROTTLE -> "%.1f %%"
            VOLTAGE -> "%.2f V"
        }
        return String.format(Locale.US, format, value)
    }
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

    /** V1: TCM DID 04FE, first byte - 40 °C; FF means invalid. */
    fun transmission(reply: String): TransmissionReply {
        var negative: Int? = null
        for (p in payloads(reply, TCM)) {
            if (p.size >= 3 && p[0] == 0x7F && p[1] == 0x22) {
                negative = p[2]
                if (negative != 0x78) return TransmissionReply(negativeCode = negative)
            }
            if (p.size >= 4 && p[0] == 0x62 && p[1] == 0x04 && p[2] == 0xFE) {
                val raw = p[3]
                return TransmissionReply(raw = raw.takeIf { it != 0xFF && it * 1.8 - 40 <= 350 })
            }
        }
        return TransmissionReply(negativeCode = negative)
    }
}
