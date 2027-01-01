package com.jeffgrove.jeepdashboard

import java.util.Locale

/** Select only explicitly chosen/remembered adapters or one unambiguous OBD name. */
object ObdAdapterSelection {
    fun choose(
        devices: List<PairedDevice>,
        currentAddress: String?,
        rememberedAddress: String?
    ): PairedDevice? {
        val current = devices.firstOrNull { it.address == currentAddress }
        if (current != null) return current
        val remembered = devices.firstOrNull { it.address == rememberedAddress }
        if (remembered != null) return remembered

        return devices.filter {
            val name = it.name.lowercase(Locale.US).filter { char -> char.isLetterOrDigit() }
            listOf("obd", "elm327", "vlinker", "veepeak").any { marker -> marker in name }
        }.singleOrNull()
    }
}
