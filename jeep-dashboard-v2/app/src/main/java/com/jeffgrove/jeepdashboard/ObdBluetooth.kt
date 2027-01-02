package com.jeffgrove.jeepdashboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import java.io.Closeable
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class PairedDevice(val name: String, val address: String)

class ObdBluetooth(context: Context) {
    private val context = context.applicationContext

    companion object {
        private val SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun requireAdapter(): BluetoothAdapter {
        if (!hasPermission()) throw SecurityException("Bluetooth permission is required.")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("This device has no Bluetooth adapter.")
        if (!adapter.isEnabled) throw IOException("Bluetooth is turned off.")
        return adapter
    }

    @SuppressLint("MissingPermission")
    fun pairedDevices(): List<PairedDevice> =
        requireAdapter().bondedDevices
            .map { PairedDevice(it.name ?: "Unnamed device", it.address) }
            .sortedWith(compareBy<PairedDevice> { it.name.lowercase() }.thenBy { it.address })

    // Create the socket before connect so Disconnect can cancel a blocked connect.
    @SuppressLint("MissingPermission")
    fun session(address: String): ObdSession {
        val device = requireAdapter().bondedDevices.firstOrNull { it.address == address }
            ?: throw IOException("The selected device is no longer paired.")
        return ObdSession(device.createRfcommSocketToServiceRecord(SPP_UUID))
    }
}

/**
 * Single outstanding request, on one background worker.
 * All vehicle requests are read-only Mode 01, Mode 03/07 or service 22.
 */
class ObdSession(private val socket: BluetoothSocket) : Closeable {
    private val closed = AtomicBoolean(false)
    private val timer = Executors.newSingleThreadScheduledExecutor()

    @SuppressLint("MissingPermission")
    fun connect() = withDeadline("Bluetooth connect", 20) { socket.connect() }

    private fun <T> withDeadline(description: String, seconds: Long, action: () -> T): T {
        if (closed.get()) throw IOException("Connection closed.")
        val timedOut = AtomicBoolean(false)
        val deadline = timer.schedule({
            timedOut.set(true)
            close()
        }, seconds, TimeUnit.SECONDS)
        try {
            val result = action()
            if (timedOut.get()) throw IOException("$description timed out after ${seconds}s.")
            return result
        } catch (e: IOException) {
            if (timedOut.get()) throw IOException("$description timed out after ${seconds}s.", e)
            throw e
        } finally {
            deadline.cancel(false)
        }
    }

    private fun command(cmd: String, timeout: Long = 5): String =
        withDeadline(cmd, timeout) {
            val output = socket.outputStream
            output.write("$cmd\r".toByteArray(Charsets.US_ASCII))
            output.flush()
            val input = socket.inputStream
            val buffer = StringBuilder()
            // Ignore an empty initial prompt and command echo; stop only at a
            // complete response prompt. Never send a second outstanding command.
            repeat(8192) {
                val value = input.read()
                if (value == -1) throw IOException("Adapter connection closed.")
                if (value == '>'.code) {
                    val reply = buffer.toString().replace('\r', '\n')
                        .lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals(cmd, ignoreCase = true) }
                        .joinToString("\n")
                    if (reply.isNotEmpty()) return@withDeadline reply
                    buffer.clear()
                } else {
                    buffer.append(value.toChar())
                }
            }
            throw IOException("$cmd response exceeded 8192 bytes.")
        }

    private fun setting(cmd: String) {
        val reply = command(cmd)
        if (reply.lineSequence().none { it.equals("OK", ignoreCase = true) }) {
            throw IOException("$cmd failed: $reply")
        }
    }

    fun initialize(): String {
        // Adapter-local configuration. Same 11-bit 500 kbit/s CAN protocol,
        // formatting and functional request header as the verified V1.
        command("ATZ", 10)
        val identification = command("ATI")
        for (cmd in listOf(
            "ATE0", "ATL0", "ATS1", "ATH1", "ATD0", "ATAL",
            "ATM0", "ATSP6", "ATCAF1", "ATCFC1", "ATFCSM0",
            "ATCRA", "ATSH7DF"
        )) setting(cmd)
        return identification
    }

    fun discoverSupportedPids(): Set<Int> {
        val supported = mutableSetOf<Int>()
        // Stop at the first bitmap that does not advertise the next bank.
        for (base in listOf(0x00, 0x20, 0x40, 0x60)) {
            val reply = command(String.format(Locale.US, "01%02X", base), 20)
            val bank = ObdProtocol.supportedPids(reply, base)
            if (bank == null) {
                // The new torque bank is optional. A negative or missing ECU
                // reply must not discard otherwise known dashboard PIDs.
                if (base == 0x60) break
                throw IOException("PID discovery %02X failed: %s".format(base, reply))
            }
            supported.addAll(bank)
            if (base + 32 !in bank) break
        }
        return supported
    }

    fun readStandard(field: LiveField): String {
        val pid = requireNotNull(field.pid)
        return command(String.format(Locale.US, "01%02X", pid))
    }

    fun readJeepDid(did: JeepDid): String {
        // Match the explicit addressing and ISO-TP flow control observed in JScan.
        // Restore functional Mode 01/03/07 settings after every request.
        val tx = String.format(Locale.US, "%03X", did.requestId)
        val rx = String.format(Locale.US, "%03X", did.responseId)
        setting("ATSH$tx")
        // These two TCM replies are single-frame and use ordinary addressing.
        if (did.requestId == 0x7E1) {
            val reply = command(did.request)
            setting("ATSH7DF")
            return reply
        }
        setting("ATCRA$rx")
        setting("ATFCSH$tx")
        setting("ATFCSD300000")
        setting("ATFCSM1")
        val reply = command(did.request)
        setting("ATFCSM0")
        setting("ATCRA")
        setting("ATSH7DF")
        return reply
    }

    fun readDid(field: LiveField): String {
        when (field) {
            LiveField.OUTSIDE -> return readJeepDid(JeepDid.OUTSIDE)
            LiveField.TRANSFER_CASE -> return readJeepDid(JeepDid.TRANSFER_STATUS)
            LiveField.LOW_RANGE_RATIO -> return readJeepDid(JeepDid.LOW_RANGE_RATIO)
            else -> Unit
        }
        val (header, request) = when (field) {
            LiveField.TRANSMISSION -> "7E1" to "2204FE"
            LiveField.GEAR -> "7E1" to "225503"
            LiveField.OIL -> "7E0" to "22022A"
            else -> error("Not a verified DID")
        }
        setting("ATSH$header")
        val reply = command(request)
        setting("ATSH7DF")
        return reply
    }

    fun readFaultCodes(): Map<String, List<String>?> {
        // Same functional Mode 03/07 requests as V1; each ECU is parsed separately.
        val stored = command("03")
        val pending = command("07")
        val result = linkedMapOf<String, List<String>?>()
        for (ecu in 0x7E8..0x7EF) {
            val a = ObdProtocol.faultCodes(stored, ecu, 3)
            val b = ObdProtocol.faultCodes(pending, ecu, 7)
            if (ecu > 0x7E9 && a == null && b == null) continue
            val name = when (ecu) {
                ObdProtocol.PCM -> "PCM"
                ObdProtocol.TCM -> "TCM"
                else -> "ECU %03X".format(ecu)
            }
            result["$name Stored"] = a
            result["$name Pending"] = b
        }
        return result
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { socket.close() }
            timer.shutdownNow()
        }
    }
}
