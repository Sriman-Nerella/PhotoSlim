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
}

private val permissions = buildList {
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.READ_MEDIA_IMAGES)
    else add(Manifest.permission.READ_EXTERNAL_STORAGE)
    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
}.toTypedArray()

@Composable
private fun DebugScreen(vm: DebugViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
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
            item { Text("Results", fontWeight = FontWeight.Bold) }
            items(s.results) { ResultCard(it) }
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
