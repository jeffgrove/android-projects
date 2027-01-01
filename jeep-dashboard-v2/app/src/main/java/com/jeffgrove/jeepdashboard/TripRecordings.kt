package com.jeffgrove.jeepdashboard

import android.content.ClipData
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Expose only temporary share copies, using read-only URI grants. */
class TripShareProvider : FileProvider()

private fun shareRecording(activity: ComponentActivity, file: File) {
    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.tripshare", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (file.extension.equals("zip", true)) "application/zip" else "text/tab-separated-values"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(activity.contentResolver, file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    activity.startActivity(Intent.createChooser(send, "Share Trip Recordings"))
}

/** List completed logs on the Logs page, including pre-v2.15 files.
 * Selection never changes or removes the original recordings. */
@Composable
fun TripRecordingsSection(activity: ComponentActivity, runtime: DashboardRuntime) {
    val primary = Color(0xFFF2F5F7)
    val secondary = Color(0xFFA4B2BF)
    val accent = Color(0xFF7DD4E2)
    var recordings by remember { mutableStateOf<List<File>>(emptyList()) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var sharing by remember { mutableStateOf(false) }
    var exportFormat by rememberSaveable { mutableStateOf(TelemetryFormat.SIMPLE.name) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(runtime.trip.running, runtime.startingTrip, runtime.activeLogFile) {
        loading = true
        try {
            recordings = withContext(Dispatchers.IO) { runtime.savedRecordings() }
            selection = selection.intersect(recordings.map { it.absolutePath }.toSet())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordings = emptyList()
            selection = emptySet()
            message = "Could Not List Recordings: ${e.message}"
        } finally {
            loading = false
        }
    }

    val selected = recordings.filter { it.absolutePath in selection }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Trip Recordings", color = primary, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp))
        if (loading) {
            Text("Loading Recordings…", color = secondary, fontSize = 14.sp)
        } else if (recordings.isEmpty()) {
            Text(if (runtime.trip.running) "Recordings Available After Trip Ends." else "No Saved Recordings.",
                color = secondary, fontSize = 14.sp)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Export Format", color = primary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                for (format in TelemetryFormat.values()) {
                    RadioButton(selected = exportFormat == format.name,
                        onClick = { exportFormat = format.name }, enabled = !sharing,
                        colors = RadioButtonDefaults.colors(selectedColor = accent, unselectedColor = secondary))
                    Text(format.label, color = primary, fontSize = 14.sp,
                        modifier = Modifier.clickable(enabled = !sharing) { exportFormat = format.name })
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val allSelected = selected.size == recordings.size
                Button(onClick = {
                    selection = if (allSelected) emptySet() else recordings.map { it.absolutePath }.toSet()
                    message = ""
                }, enabled = !sharing, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34414D), contentColor = primary)) {
                    Text(if (allSelected) "Deselect All" else "Select All")
                }
                Button(onClick = {
                    val requested = selected
                    val format = TelemetryFormat.valueOf(exportFormat)
                    sharing = true
                    message = ""
                    scope.launch {
                        try {
                            val shareFile = withContext(Dispatchers.IO) {
                                val available = runtime.savedRecordings().map { it.canonicalPath }.toSet()
                                check(requested.all { it.canonicalPath in available }) {
                                    "One Or More Recordings Are No Longer Available"
                                }
                                TripLogFiles.prepareShare(File(activity.cacheDir, "trip-exports"), requested, format)
                            }
                            shareRecording(activity, shareFile)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = "Could Not Share Recordings: ${e.message}"
                        } finally {
                            sharing = false
                        }
                    }
                }, enabled = !sharing && selected.isNotEmpty(), modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF285A8E), contentColor = primary)) {
                    Text(if (sharing) "Preparing…" else if (selected.isEmpty()) "Share" else "Share (${selected.size})")
                }
            }
            recordings.forEach { recording ->
                key(recording.absolutePath) {
                    val checked = recording.absolutePath in selection
                    fun toggle(next: Boolean) {
                        selection = if (next) selection + recording.absolutePath
                            else selection - recording.absolutePath
                        message = ""
                    }
                    Row(Modifier.fillMaxWidth().clickable(enabled = !sharing) { toggle(!checked) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = checked, onCheckedChange = { toggle(it) }, enabled = !sharing,
                            colors = CheckboxDefaults.colors(checkedColor = accent, uncheckedColor = secondary))
                        Column(Modifier.weight(1f)) {
                            Text(recording.name, color = primary, fontSize = 14.sp)
                            Text(Formatter.formatShortFileSize(activity, recording.length()),
                                color = secondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = Color(0xFFE7BE44), fontSize = 13.sp)
        Text("Share to Google Drive or email. Originals are retained. Archive recordings before uninstalling.",
            color = secondary, fontSize = 12.sp)
    }
}
