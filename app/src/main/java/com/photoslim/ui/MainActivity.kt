package com.photoslim.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.photoslim.R
import com.photoslim.convert.Converter
import com.photoslim.device.BatteryGuidance
import com.photoslim.util.Permissions

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PhotoSlimTheme { App(vm) } }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }
}

@Composable
private fun PhotoSlimTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class Tab(val label: String, val icon: Int) {
    DASHBOARD("Dashboard", R.drawable.ic_nav_home),
    HISTORY("History", R.drawable.ic_nav_history),
    SETTINGS("Settings", R.drawable.ic_nav_settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(vm: MainViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(Tab.DASHBOARD) }
    var tools by rememberSaveable { mutableStateOf(false) }
    var askedOnce by rememberSaveable { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.onResume()
    }
    val requestPermissions: () -> Unit = {
        // After a "Don't allow", Android stops showing the dialog: send the user to app info instead.
        if (askedOnce && !Permissions.hasFullImageAccess(context)) context.tryStart(BatteryGuidance.appDetailsIntent(context))
        else launcher.launch(Permissions.runtime)
        askedOnce = true
    }
    LaunchedEffect(Unit) {
        if (!Permissions.hasFullImageAccess(context)) { launcher.launch(Permissions.runtime); askedOnce = true }
    }
    BackHandler(enabled = tools) { tools = false }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (tools) "Tools" else if (tab == Tab.DASHBOARD) "PhotoSlim" else tab.label) },
                navigationIcon = { if (tools) TextButton(onClick = { tools = false }) { Text("Back") } },
            )
        },
        bottomBar = {
            if (!tools) {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(painterResource(t.icon), contentDescription = null) },
                            label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        val content = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = content,
            verticalArrangement = Arrangement.spacedBy(if (tab == Tab.HISTORY && !tools) 0.dp else 12.dp),
        ) {
            when {
                tools -> toolsItems(s, vm)
                tab == Tab.DASHBOARD -> item { DashboardScreen(s, vm, requestPermissions, openHistory = { tab = Tab.HISTORY }) }
                tab == Tab.HISTORY -> historyItems(s, vm)
                tab == Tab.SETTINGS -> item { SettingsScreen(s, vm, openTools = { tools = true; vm.loadCameraPhotos() }) }
            }
        }
    }
}

/** Manual conversion of recent camera photos (the Phase 2 prototype tool), for testing. */
private fun androidx.compose.foundation.lazy.LazyListScope.toolsItems(s: MainViewModel.State, vm: MainViewModel) {
    item {
        SectionCard("Acceptance check") {
            Text(
                "Compares every camera photo since auto-convert was turned on with its HEIC: nothing missed, " +
                    "no duplicates, originals untouched, same resolution, date, camera and location.",
                style = MaterialTheme.typography.bodySmall,
            )
            androidx.compose.material3.Button(onClick = vm::runAcceptanceCheck, enabled = !s.checking) {
                Text(if (s.checking) "Checking…" else "Run check")
            }
            s.acceptance?.let { r ->
                Text(
                    if (r.passed) "✓ PASS" else "✗ FAIL",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (r.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                r.summary.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                r.problems.forEach { Text("✗ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                r.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    item {
        Text("Convert a photo manually", style = MaterialTheme.typography.titleMedium)
        Text(
            "Tap a recent camera photo to convert it now, even if it was converted before (the HEIC is replaced). " +
                "Uses the current quality and GPS settings.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    items(s.results) { o ->
        SectionCard {
            when (o) {
                is Converter.Outcome.Success -> {
                    Text("✓ ${o.outputName ?: o.sourceName}", fontWeight = FontWeight.Medium)
                    Text(
                        "${formatBytes(o.sourceBytes)} → ${formatBytes(o.outputBytes)} · ${o.width}×${o.height} · " +
                            "encode ${o.encodeMs} ms · total ${o.totalMs} ms",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val v = o.verify
                    Text(
                        "EXIF: ${v.dateTimeOriginal ?: "no date"} · GPS ${if (v.hasGps) "yes" else "no"} · ${v.make.orEmpty()} ${v.model.orEmpty()}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                is Converter.Outcome.Failure -> {
                    Text("✗ ${o.sourceName}", fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error)
                    Text(o.reason, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    items(s.photos, key = { it.id }) { p ->
        val busy = p.id in s.busy
        Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { vm.convert(p) }) {
            Text(p.displayName + if (busy) "  · converting…" else "", fontWeight = FontWeight.Medium)
            Text("${formatBytes(p.size)} · ${p.width}×${p.height}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
