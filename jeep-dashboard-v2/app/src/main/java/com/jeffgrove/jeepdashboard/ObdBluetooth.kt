package com.jeffgrove.jeepdashboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class PairedDevice(
    val name: String,
    val address: String
)

/**
 * Bluetooth Classic transport for a single adapter identification test.
 * Call identify() on a background thread. No vehicle requests are sent.
 */
class ObdBluetooth(context: Context) {
    private val context = context.applicationContext

    companion object {
        private val SPP_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private const val TIMEOUT_SECONDS = 20L
        private const val MAX_RESPONSE_BYTES = 4096
    }

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun requireAdapter(): BluetoothAdapter {
        if (!hasPermission()) {
            throw SecurityException("Bluetooth permission is required.")
        }

        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("This device has no Bluetooth adapter.")

        if (!adapter.isEnabled) {
            throw IOException("Bluetooth is turned off.")
        }

        return adapter
    }

    @SuppressLint("MissingPermission")
    fun pairedDevices(): List<PairedDevice> =
        requireAdapter().bondedDevices
            .map { device ->
                PairedDevice(device.name ?: "Unnamed device", device.address)
            }
            .sortedWith(compareBy<PairedDevice> { it.name.lowercase() }.thenBy { it.address })

    @SuppressLint("MissingPermission")
    fun identify(address: String, onConnected: () -> Unit): String {
        val adapter = requireAdapter()
        val device = adapter.bondedDevices.firstOrNull { it.address == address }
            ?: throw IOException("The selected device is no longer paired.")

        // Use authenticated RFCOMM/SPP. No discovery or vehicle polling.
        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        val timedOut = AtomicBoolean(false)
        val timer = Executors.newSingleThreadScheduledExecutor()

        val deadline = timer.schedule({
            timedOut.set(true)
            runCatching { socket.close() }
        }, TIMEOUT_SECONDS, TimeUnit.SECONDS)

        try {
            socket.connect()
            onConnected()

            val output = socket.outputStream
            output.write("ATI\r".toByteArray(Charsets.US_ASCII))
            output.flush()

            val input = socket.inputStream
            val buffer = StringBuilder()
            var receivedBytes = 0

            // Read the complete, prompt-terminated adapter response.
            // Ignore an empty initial prompt and optional command echo.
            while (receivedBytes < MAX_RESPONSE_BYTES) {
                val value = input.read()
                if (value == -1) {
                    throw IOException("Connection closed before the adapter replied.")
                }

                receivedBytes++

                if (value == '>'.code) {
                    val response = buffer.toString()
                        .replace('\r', '\n')
                        .lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.equals("ATI", ignoreCase = true) }
                        .joinToString("\n")

                    if (response.isNotEmpty()) {
                        return response
                    }

                    buffer.clear()
                } else {
                    buffer.append(value.toChar())
                }
            }

            throw IOException("Adapter response exceeded the test buffer.")
        } catch (e: IOException) {
            if (timedOut.get()) {
                throw IOException("Test timed out after $TIMEOUT_SECONDS seconds.", e)
            }

            throw e
        } finally {
            deadline.cancel(false)
            timer.shutdownNow()
            runCatching { socket.close() }
        }
    }
}
