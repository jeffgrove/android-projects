package com.jeffgrove.jeepdashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DashboardSettings(runtime: DashboardRuntime) {
    val config = runtime.inclineConfig
    var fuelCapacity by rememberSaveable { mutableStateOf(runtime.fuelTankCapacityGal?.toString().orEmpty()) }
    var fuelMessage by rememberSaveable { mutableStateOf("") }
    var fuelSaved by rememberSaveable { mutableStateOf(false) }
    var downWarning by rememberSaveable { mutableStateOf(config.pitchDownWarning.toString()) }
    var downCritical by rememberSaveable { mutableStateOf(config.pitchDownCritical.toString()) }
    var upWarning by rememberSaveable { mutableStateOf(config.pitchUpWarning.toString()) }
    var upCritical by rememberSaveable { mutableStateOf(config.pitchUpCritical.toString()) }
    var rollWarning by rememberSaveable { mutableStateOf(config.rollWarning.toString()) }
    var rollCritical by rememberSaveable { mutableStateOf(config.rollCritical.toString()) }
    var message by rememberSaveable { mutableStateOf("") }
    var saved by rememberSaveable { mutableStateOf(false) }
    val primary = Color(0xFFF2F5F7)
    val secondary = Color(0xFFA4B2BF)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Inclination Warnings", color = primary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text("User-defined thresholds, not rollover limits. Enter positive magnitudes for both directions.",
            color = secondary, fontSize = 13.sp)
        Text("Pitch: Nose Down", color = primary, fontWeight = FontWeight.Bold)
        ThresholdPair(downWarning, { downWarning = it; message = "" }, downCritical,
            { downCritical = it; message = "" })
        Text("Pitch: Nose Up", color = primary, fontWeight = FontWeight.Bold)
        ThresholdPair(upWarning, { upWarning = it; message = "" }, upCritical,
            { upCritical = it; message = "" })
        Text("Roll: Both Directions", color = primary, fontWeight = FontWeight.Bold)
        ThresholdPair(rollWarning, { rollWarning = it; message = "" }, rollCritical,
            { rollCritical = it; message = "" })
        Button(onClick = {
            val values = listOf(downWarning, downCritical, upWarning, upCritical, rollWarning, rollCritical)
                .map { it.trim().toDoubleOrNull() }
            val next = if (values.all { it != null })
                InclinationConfig(requireNotNull(values[0]), requireNotNull(values[1]),
                    requireNotNull(values[2]), requireNotNull(values[3]),
                    requireNotNull(values[4]), requireNotNull(values[5])) else null
            saved = next != null && runtime.saveInclineConfig(next)
            message = if (saved) "Saved" else "Enter 0 < Warning < Critical < Scale Limit (Pitch 40, Roll 30)."
        }) { Text("Save Thresholds") }
        if (message.isNotEmpty()) Text(message, color = if (saved) Color(0xFF54C985) else Color(0xFFE7BE44),
            fontSize = 14.sp)
        Text("Fuel", color = primary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = fuelCapacity, onValueChange = { fuelCapacity = it; fuelMessage = "" },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(parameterTitle("Fuel Tank Capacity", "gal")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = primary, unfocusedTextColor = primary,
                focusedLabelColor = Color(0xFF7DD4E2), unfocusedLabelColor = secondary,
                focusedBorderColor = Color(0xFF7DD4E2), unfocusedBorderColor = Color(0xFF34414D),
                cursorColor = Color(0xFF7DD4E2)))
        Button(onClick = {
            fuelSaved = runtime.saveFuelTankCapacity(fuelCapacity)
            fuelMessage = if (!fuelSaved) "Enter A Positive Capacity Or Leave Blank." else "Saved"
        }) { Text("Save Fuel Capacity") }
        if (fuelMessage.isNotEmpty()) Text(fuelMessage,
            color = if (fuelSaved) Color(0xFF54C985) else Color(0xFFE7BE44), fontSize = 14.sp)
    }
}

@Composable
private fun ThresholdPair(warning: String, onWarning: (String) -> Unit, critical: String, onCritical: (String) -> Unit) {
    val colors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color(0xFFF2F5F7), unfocusedTextColor = Color(0xFFF2F5F7),
        focusedLabelColor = Color(0xFF7DD4E2), unfocusedLabelColor = Color(0xFFA4B2BF),
        focusedBorderColor = Color(0xFF7DD4E2), unfocusedBorderColor = Color(0xFF34414D),
        cursorColor = Color(0xFF7DD4E2)
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = warning, onValueChange = onWarning, modifier = Modifier.weight(1f),
            label = { Text(parameterTitle("Warning", "deg")) }, singleLine = true, colors = colors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        OutlinedTextField(value = critical, onValueChange = onCritical, modifier = Modifier.weight(1f),
            label = { Text(parameterTitle("Critical", "deg")) }, singleLine = true, colors = colors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
}
