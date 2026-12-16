package com.photoslim.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.photoslim.data.Settings
import com.photoslim.device.BatteryGuidance

private const val HOUR = 60 * 60 * 1000L

private enum class Health { OK, WARN, ERROR, OFF }

private data class Status(val health: Health, val title: String, val detail: String)

private fun status(s: MainViewModel.State): Status {
    val cap = s.capability
    return when {
        cap != null && !cap.supported ->
            Status(Health.ERROR, "HEIC not supported", "This phone has no HEIC encoder. Nothing will be converted.")
        !s.fullAccess ->
            Status(Health.ERROR, "Photo access needed", "Allow access to all photos (not \"Select photos\") so new camera photos can be seen.")
        !s.autoConvert ->
            Status(Health.OFF, "Auto-convert is off", "Turn it on to convert new camera photos to HEIC automatically.")
        s.pausedUntil > System.currentTimeMillis() ->
            Status(
                Health.WARN,
                if (s.pausedUntil == Settings.PAUSED_UNTIL_RESUMED) "Paused" else "Paused until ${formatClock(s.pausedUntil)}",
                "New photos are noted and converted when the pause ends. Originals are untouched meanwhile.",
            )
        s.reliableMode && s.serviceRunning ->
            Status(Health.OK, "Watching for new photos", "Reliable mode: new photos are converted within seconds.")
        s.reliableMode ->
            Status(Health.WARN, "Reliable mode is starting", "If this stays, open Background setup below.")
        !s.batteryExempt ->
            Status(Health.WARN, "On, but may be delayed", "Battery optimization can hold background work for a long time. Allow unrestricted battery below.")
        else ->
            Status(Health.OK, "On (background jobs)", "Photos are converted shortly after they are taken; may be delayed while the phone is warm. Reliable mode converts within seconds.")
    }
}

@Composable
internal fun DashboardScreen(
    s: MainViewModel.State,
    vm: MainViewModel,
    requestPermissions: () -> Unit,
    openHistory: () -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusCard(s, vm, requestPermissions)
        StatsCard(s)
        s.lastDone?.let { r ->
            SectionCard("Latest conversion") {
                Row(
                    Modifier.fillMaxWidth().clickable { r.outputUri?.let { context.tryStart(viewImageIntent(Uri.parse(it))) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Thumbnail(r.outputUri?.let(Uri::parse), 64.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.outputName ?: r.sourceName, fontWeight = FontWeight.Medium)
                        val out = r.outputSize ?: 0
                        Text(
                            "${formatBytes(r.sourceSize)} → ${formatBytes(out)} · ${percentSmaller(r.sourceSize, out)} smaller",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(formatTime(r.updatedAt), style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = openHistory) { Text("See all history") }
            }
        }
        SetupCard(s, requestPermissions)
    }
}

@Composable
private fun StatusCard(s: MainViewModel.State, vm: MainViewModel, requestPermissions: () -> Unit) {
    val st = status(s)
    val dot = when (st.health) {
        Health.OK -> Color(0xFF2E7D32)
        Health.WARN -> Color(0xFFF9A825)
        Health.ERROR -> MaterialTheme.colorScheme.error
        Health.OFF -> MaterialTheme.colorScheme.outline
    }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(12.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(10.dp))
                Text(st.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Switch(checked = s.autoConvert, onCheckedChange = vm::setAutoConvert, enabled = s.fullAccess)
            }
            Text(st.detail, style = MaterialTheme.typography.bodyMedium)
            val paused = s.pausedUntil > System.currentTimeMillis()
            if (s.autoConvert && s.fullAccess && !paused && s.screenOffOnly) {
                Text("Converts only while the screen is off, so nothing changes while you use the phone.", style = MaterialTheme.typography.bodySmall)
            }
            if (s.autoConvert && s.waitingCount > 0) {
                Text(
                    "${s.waitingCount} photo(s) waiting" + when {
                        paused -> " for the pause to end"
                        s.screenOffOnly -> " for the screen to turn off"
                        else -> ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
            if (s.autoConvert && s.fullAccess) {
                if (paused) {
                    Button(onClick = vm::resume) { Text("Resume now") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Pause", style = MaterialTheme.typography.labelLarge)
                        AssistChip(onClick = { vm.pause(HOUR) }, label = { Text("1 h") })
                        AssistChip(onClick = { vm.pause(3 * HOUR) }, label = { Text("3 h") })
                        AssistChip(onClick = { vm.pause(null) }, label = { Text("Until I resume") })
                    }
                }
            }
            if (!s.fullAccess) Button(onClick = requestPermissions) { Text("Allow photo access") }
            if (s.autoConvert && s.fullAccess) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (s.lastScanAt > 0) "Last check ${formatTime(s.lastScanAt)}" else "Not checked yet",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = vm::scanNow) { Text("Convert now") }
                }
            }
        }
    }
}

@Composable
private fun StatsCard(s: MainViewModel.State) {
    SectionCard("Storage") {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(formatBytes(s.savedBytes), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text("saved", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 6.dp))
        }
        if (s.originalBytes > 0) {
            LinearProgressIndicator(
                progress = { (s.heicBytes.toFloat() / s.originalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
            )
            Text(
                "HEIC copies use ${formatBytes(s.heicBytes)} instead of ${formatBytes(s.originalBytes)} " +
                    "(${percentSmaller(s.originalBytes, s.heicBytes)} smaller). Originals are kept until you delete them.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("Today", s.today)
            Stat("Converted", s.converted)
            Stat("Pending", s.pending)
            Stat("Failed", s.failed, if (s.failed > 0) MaterialTheme.colorScheme.error else null)
        }
    }
}

@Composable
private fun Stat(label: String, value: Int, color: Color? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.headlineSmall, color = color ?: MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/** Shown only while something still needs attention. */
@Composable
private fun SetupCard(s: MainViewModel.State, requestPermissions: () -> Unit) {
    val context = LocalContext.current
    val items = buildList {
        if (!s.mediaLocation && s.fullAccess) add("Photo location access is off: GPS will be missing from HEIC copies." to requestPermissions)
        if (s.reliableMode && !s.notifications) add("Notifications are off: Reliable mode's status notification is hidden." to requestPermissions)
        if (s.autoConvert && !s.batteryExempt) {
            add("Battery optimization may delay conversions." to { context.tryStart(BatteryGuidance.requestExemptionIntent(context)) })
        }
    }
    if (items.isEmpty()) return
    SectionCard("Needs attention") {
        items.forEach { (text, action) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = action) { Text("Fix") }
            }
        }
    }
}
