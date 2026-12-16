package com.photoslim.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.photoslim.convert.Converter
import com.photoslim.media.CameraSource
import com.photoslim.media.OutputPublisher
import com.photoslim.data.ConversionRecord
import com.photoslim.util.Permissions
import com.photoslim.device.BatteryGuidance
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: DebugViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { DebugScreen(vm) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }
}

private val permissions = Permissions.runtime

@Composable
private fun DebugScreen(vm: DebugViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.onResume() }
    LaunchedEffect(Unit) { launcher.launch(permissions) }

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("PhotoSlim – conversion prototype", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
            val cap = s.capability
            Text(
                when {
                    cap == null -> "Checking HEIC encoder…"
                    cap.supported -> "Encoder: ${cap.encoderName} (${cap.kind})"
                    else -> "HEIC unsupported: ${cap.kind}"
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text("Output: ${OutputPublisher.OUTPUT_RELATIVE_PATH}", style = MaterialTheme.typography.bodySmall)
        }
        item { AutoConvertCard(s, vm) }
        item { BatteryCard(s) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Quality")
                Spacer(Modifier.width(8.dp))
                listOf(85, 90, 95).forEach { q ->
                    FilterChip(selected = s.quality == q, onClick = { vm.setQuality(q) }, label = { Text("$q") })
                    Spacer(Modifier.width(6.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Preserve GPS", Modifier.weight(1f))
                Switch(checked = s.preserveGps, onCheckedChange = vm::setPreserveGps)
            }
            Button(onClick = { launcher.launch(permissions) }) { Text("Grant access / refresh list") }
            s.error?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error) }
        }
        if (s.results.isNotEmpty()) {
            item { Text("Manual results", fontWeight = FontWeight.Bold) }
            items(s.results) { ResultCard(it) }
        }
        if (s.recent.isNotEmpty()) {
            item {
                HorizontalDivider()
                Text("History (latest 20)", fontWeight = FontWeight.Bold)
            }
            items(s.recent, key = { "h${it.sourceId}" }) { HistoryRow(it) }
        }
        item {
            HorizontalDivider()
            Text("Camera photos (${CameraSource.CAMERA_RELATIVE_PATH}) – tap to convert", fontWeight = FontWeight.Bold)
            if (s.photos.isEmpty()) Text("None found. Grant full photo access (not \"Select photos\").", style = MaterialTheme.typography.bodySmall)
        }
        items(s.photos, key = { it.id }) { p ->
            val busy = p.id in s.busy
            Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { vm.convert(p) }.padding(vertical = 6.dp)) {
                Text(p.displayName + if (busy) "  – converting…" else "")
                Text("${mb(p.size)} · ${p.width}×${p.height}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun AutoConvertCard(s: DebugViewModel.State, vm: DebugViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-convert new photos", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Switch(checked = s.autoConvert, onCheckedChange = vm::setAutoConvert)
            }
            if (!s.fullAccess) {
                Text("Full photo access is required (not \"Select photos\").", color = MaterialTheme.colorScheme.error)
            }
            if (s.watermarkSec > 0) {
                Text("Converting photos taken after ${time(s.watermarkSec * 1000)}", style = MaterialTheme.typography.bodySmall)
            }
            val byStatus = s.counts.associateBy { it.status }
            val done = byStatus[ConversionRecord.DONE]
            Text(
                "Converted ${done?.count ?: 0} · Failed ${byStatus[ConversionRecord.FAILED]?.count ?: 0} · " +
                    "Pending ${(byStatus[ConversionRecord.PENDING]?.count ?: 0) + (byStatus[ConversionRecord.IN_PROGRESS]?.count ?: 0)}",
            )
            if (done != null && done.sourceBytes > 0) {
                Text("${mb(done.sourceBytes)} → ${mb(done.outputBytes)} (saved ${mb(done.sourceBytes - done.outputBytes)})")
            }
            if (s.lastScan.isNotBlank()) {
                Text("Last scan ${time(s.lastScanAt)}: ${s.lastScan}", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = vm::scanNow, enabled = s.autoConvert) { Text("Scan now") }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Reliable mode", fontWeight = FontWeight.Bold)
                    Text(
                        "Always-on watcher with a silent notification. Converts within seconds, even when " +
                            "the phone is warm and Android holds back background jobs. Recommended.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = s.reliableMode, onCheckedChange = vm::setReliableMode, enabled = s.autoConvert)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Start on device boot", Modifier.weight(1f))
                Switch(checked = s.startOnBoot, onCheckedChange = vm::setStartOnBoot)
            }
        }
    }
}

@Composable
private fun BatteryCard(s: DebugViewModel.State) {
    val context = LocalContext.current
    fun open(intent: android.content.Intent) {
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Not available on this device: ${e.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Background setup (Vivo / iQOO)", fontWeight = FontWeight.Bold)
            Text(
                if (s.batteryExempt) "✓ Battery optimization: unrestricted"
                else "✗ Battery optimization is on – background conversion may be delayed",
                color = if (s.batteryExempt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            if (!s.batteryExempt) {
                Button(onClick = { open(BatteryGuidance.requestExemptionIntent(context)) }) { Text("Allow unrestricted battery") }
            }
            s.vendorShortcuts.forEach { sc ->
                Button(onClick = { open(sc.intent) }) { Text(sc.label) }
            }
            Button(onClick = { open(BatteryGuidance.appDetailsIntent(context)) }) { Text("App settings (Autostart, battery)") }
            BatteryGuidance.steps.forEachIndexed { i, step ->
                Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun HistoryRow(r: ConversionRecord) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val mark = when (r.status) {
            ConversionRecord.DONE -> "✓"
            ConversionRecord.FAILED -> "✗"
            else -> "…"
        }
        Text("$mark ${r.sourceName} → ${r.outputName ?: r.status}")
        val sizes = if (r.outputSize != null) "${mb(r.sourceSize)} → ${mb(r.outputSize)}" else mb(r.sourceSize)
        val redone = if (r.revisions > 0) " · redone ×${r.revisions} (camera finished processing)" else ""
        Text("$sizes · ${time(r.updatedAt)} · attempts ${r.attempts}$redone", style = MaterialTheme.typography.bodySmall)
        r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

private fun time(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(ms))

@Composable
private fun ResultCard(o: Converter.Outcome) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            when (o) {
                is Converter.Outcome.Success -> {
                    Text("✓ ${o.sourceName} → ${o.outputName ?: "(not published)"}", fontWeight = FontWeight.Bold)
                    val saved = 100.0 * (o.sourceBytes - o.outputBytes) / o.sourceBytes
                    Text("${mb(o.sourceBytes)} → ${mb(o.outputBytes)}  (${String.format(Locale.US, "%.0f", saved)}% smaller)")
                    Text("${o.width}×${o.height} · encode ${o.encodeMs} ms · total ${o.totalMs} ms")
                    val v = o.verify
                    Text(
                        "EXIF out: date=${v.dateTimeOriginal ?: "—"} · orient=${v.orientation} · GPS=${if (v.hasGps) "yes" else "no"} · ${v.make ?: ""} ${v.model ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    o.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                }
                is Converter.Outcome.Failure -> {
                    Text("✗ ${o.sourceName}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    Text(o.reason + if (o.retryable) " (will retry)" else "")
                }
            }
        }
    }
}

private fun mb(bytes: Long) = String.format(Locale.US, "%.2f MB", bytes / 1_048_576.0)
