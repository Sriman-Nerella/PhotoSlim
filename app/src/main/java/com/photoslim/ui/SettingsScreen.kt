package com.photoslim.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.photoslim.device.BatteryGuidance
import com.photoslim.media.CameraSource
import com.photoslim.media.OutputPublisher

@Composable
internal fun SettingsScreen(s: MainViewModel.State, vm: MainViewModel, openTools: () -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("Conversion") {
            Text("HEIC quality", fontWeight = FontWeight.Medium)
            val qualities = listOf(85, 90, 95)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                qualities.forEachIndexed { i, q ->
                    SegmentedButton(
                        selected = s.quality == q,
                        onClick = { vm.setQuality(q) },
                        shape = SegmentedButtonDefaults.itemShape(i, qualities.size),
                    ) { Text("$q") }
                }
            }
            Text(
                when (s.quality) {
                    85 -> "Smallest files. Fine detail (hair, foliage) may soften slightly."
                    95 -> "Closest to the original, larger files."
                    else -> "Recommended balance of size and detail."
                } + " Applies to photos converted from now on.",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
            ToggleRow(
                "Keep location (GPS)",
                "Copy the photo's location into the HEIC.",
                s.preserveGps,
                vm::setPreserveGps,
            )
        }

        SectionCard("Background") {
            ToggleRow(
                "Convert only when the screen is off",
                "New HEICs never appear while you are using the phone (showing or browsing photos). Photos are converted when you lock it or put it away. \"Convert now\" on the Dashboard always converts straight away.",
                s.screenOffOnly,
                vm::setScreenOffOnly,
            )
            ToggleRow(
                "Reliable mode",
                "An always-on watcher with a silent notification. Converts within seconds, even when Android holds back background jobs (for example while the phone is warm). Uses very little battery.",
                s.reliableMode,
                vm::setReliableMode,
                enabled = s.autoConvert,
            )
            ToggleRow(
                "Start after reboot",
                "Resume watching after the phone restarts. Vivo delivers this about 5 minutes after boot.",
                s.startOnBoot,
                vm::setStartOnBoot,
            )
            if (s.watermarkSec > 0) {
                Text(
                    "Converting photos taken after ${formatTime(s.watermarkSec * 1000)}. Older photos are left alone.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        SectionCard("Background setup (Vivo / iQOO)") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (s.batteryExempt) "✓ Battery: unrestricted" else "Battery optimization is on",
                    color = if (s.batteryExempt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                if (!s.batteryExempt) {
                    TextButton(onClick = { context.tryStart(BatteryGuidance.requestExemptionIntent(context)) }) { Text("Allow") }
                }
            }
            s.vendorShortcuts.forEach { sc ->
                OutlinedButton(onClick = { context.tryStart(sc.intent) }, modifier = Modifier.fillMaxWidth()) { Text(sc.label) }
            }
            OutlinedButton(onClick = { context.tryStart(BatteryGuidance.appDetailsIntent(context)) }, modifier = Modifier.fillMaxWidth()) {
                Text("App info (Autostart, battery)")
            }
            BatteryGuidance.steps.forEachIndexed { i, step ->
                Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall)
            }
        }

        SectionCard("About") {
            val cap = s.capability
            Info("Version", runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?")
            Info(
                "Encoder",
                when {
                    cap == null -> "Checking…"
                    cap.supported -> "${cap.encoderName} (${cap.kind})"
                    else -> "Not supported (${cap.kind})"
                },
            )
            Info("Reads", CameraSource.CAMERA_RELATIVE_PATH)
            Info("Saves to", OutputPublisher.OUTPUT_RELATIVE_PATH)
            Text(
                "Originals are never changed or deleted. Photos are only ever saved as HEIC; if conversion fails, nothing is saved.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = openTools) { Text("Tools: convert a photo manually") }
        }
    }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Info(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.width(80.dp))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
