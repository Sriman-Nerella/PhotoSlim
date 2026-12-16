package com.photoslim.ui

import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.photoslim.data.ConversionRecord

/** History is a section of the main LazyColumn so long lists scroll efficiently. */
internal fun LazyListScope.historyItems(s: MainViewModel.State, vm: MainViewModel) {
    item {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainViewModel.HistoryFilter.entries.forEach { f ->
                FilterChip(selected = s.historyFilter == f, onClick = { vm.setHistoryFilter(f) }, label = { Text(f.label) })
            }
        }
    }
    if (s.history.isEmpty()) {
        item {
            Text(
                if (s.historyFilter == MainViewModel.HistoryFilter.ALL) "No photos converted yet. New camera photos appear here."
                else "Nothing here.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        }
    }
    items(s.history, key = { it.sourceId }) { r ->
        HistoryRow(r, onRetry = { vm.retry(r) })
        HorizontalDivider()
    }
    if (s.history.size >= s.historyLimit) {
        item { TextButton(onClick = vm::showMoreHistory) { Text("Show more") } }
    }
}

/** Short flags worth seeing in the list; the routine notes stay in the details. */
private fun badges(r: ConversionRecord): List<String> {
    val notes = r.notes.orEmpty()
    return buildList {
        if ("HDR" in notes) add("HDR lost")
        if ("Motion photo" in notes) add("Motion lost")
        if (r.revisions > 0) add("Redone after camera processing")
        if ("Recovered" in notes) add("Recovered")
        if ("GPS removed" in notes || "GPS is redacted" in notes) add("No GPS")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryRow(r: ConversionRecord, onRetry: () -> Unit) {
    val context = LocalContext.current
    var expanded by rememberSaveable(r.sourceId) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 10.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(r.outputUri?.let(Uri::parse))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.sourceName, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = when (r.status) {
                    ConversionRecord.DONE -> {
                        val out = r.outputSize ?: 0
                        "${formatBytes(r.sourceSize)} → ${formatBytes(out)} · ${percentSmaller(r.sourceSize, out)} smaller"
                    }
                    ConversionRecord.FAILED -> "Failed"
                    ConversionRecord.IN_PROGRESS -> "Converting…"
                    else -> "Waiting to retry"
                }
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.status == ConversionRecord.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(formatTime(r.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val b = badges(r)
        if (b.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                b.forEach { Badge(it) }
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 68.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                r.outputName?.let { Detail("Saved as DCIM/PhotoSlim/$it") }
                Detail("Attempts: ${r.attempts}" + if (r.revisions > 0) " · redone ${r.revisions}×" else "")
                r.notes?.lines()?.filter { it.isNotBlank() }?.forEach { Detail("• $it") }
                r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.outputUri?.let { uri ->
                        OutlinedButton(onClick = { context.tryStart(viewImageIntent(Uri.parse(uri))) }) { Text("Open HEIC") }
                    }
                    if (r.status == ConversionRecord.FAILED) OutlinedButton(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}

@Composable
private fun Detail(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
