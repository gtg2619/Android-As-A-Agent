package io.androidasaagent.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.androidasaagent.app.experience.SavedScript
import io.androidasaagent.app.ui.MainViewModel
import io.androidasaagent.app.ui.i18n.LocalStrings

@Composable
fun ScriptsScreen(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val scripts by viewModel.scripts.collectAsState()
    val skills by viewModel.skills.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val lastResult by viewModel.lastScriptResult.collectAsState()
    val debugOutput by viewModel.debugOutput.collectAsState()
    val isDebugRunning by viewModel.isDebugRunning.collectAsState()
    val activeProvider by viewModel.activeProvider.collectAsState()
    val clipboard = LocalClipboardManager.current

    var tab by remember { mutableIntStateOf(0) } // 0=Scripts, 1=Skills, 2=Debug, 3=Logs
    var editingScript by remember { mutableStateOf<SavedScript?>(null) }
    var viewingSkill by remember { mutableStateOf<Pair<String, String>?>(null) }
    var replCode by remember {
        mutableStateOf("return { awake: utils.screen.isAwake(), size: utils.screen.size(), proxy: utils.net.proxyInfo(), app: utils.ui.currentApp() };")
    }
    var termuxCmd by remember { mutableStateOf("uname -a && bash --version | head -n 1") }
    var logFilter by remember { mutableStateOf("") }
    var logLevelFilter by remember { mutableStateOf("ALL") }

    Scaffold(
        floatingActionButton = {
            if (tab == 0) {
                FloatingActionButton(onClick = {
                    editingScript = SavedScript(
                        name = "custom_ui_flow",
                        description = "Human-like UI automation script",
                        code = "if (!utils.screen.isAwake()) utils.screen.wakeUp();\nreturn utils.ui.currentApp();"
                    )
                }) {
                    Icon(Icons.Default.Add, contentDescription = "New Script")
                }
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(s.expTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("${s.subTabScripts} (${scripts.size})") }) }
                item { FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("${s.subTabSkills} (${skills.size})") }) }
                item { FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text(s.subTabDebug) }) }
                item { FilterChip(selected = tab == 3, onClick = { tab = 3 }, label = { Text("${s.subTabLogs} (${logs.size})") }) }
            }

            when (tab) {
                0 -> {
                    lastResult?.let { res ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "${if (res.ok) "OK" else "ERR"} · ${res.durationMs}ms · cleanedVDisplays=${res.cleanedUpVirtualDisplays}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = (res.result.ifBlank { res.error }).take(600),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(scripts, key = { it.name }) { sc ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${sc.name}  (v${sc.version})", fontWeight = FontWeight.SemiBold)
                                            Text(
                                                text = "mode=${sc.executionMode} · ok=${sc.successCount}/${sc.runCount} · avg=${sc.avgDurationMs}ms",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { viewModel.runSavedScript(sc) }) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = s.runNow, tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    Text(sc.description, style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { editingScript = sc }) { Text(s.editCode) }
                                        TextButton(onClick = { viewModel.deleteScript(sc.name) }) { Text(s.delete) }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(skills, key = { it.name }) { sk ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(sk.name, fontWeight = FontWeight.SemiBold)
                                Text(sk.description, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "triggers: ${sk.triggers}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = { viewingSkill = sk.name to viewModel.readSkill(sk.name) }) {
                                    Text("SKILL.md")
                                }
                            }
                        }
                    }
                }

                2 -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isDebugRunning) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    // Quick hardware & API diagnostics
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (s.isZh) "一键硬件与连通性诊断" else "One-Tap Diagnostics", fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { viewModel.runDebugHardwareProbe() }, modifier = Modifier.weight(1f)) {
                                    Text(if (s.isZh) "硬件/触控探测" else "Hardware Probe")
                                }
                                OutlinedButton(onClick = { viewModel.pingProvider(activeProvider) }, modifier = Modifier.weight(1f)) {
                                    Text("Ping ${activeProvider.displayName}")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { viewModel.runDebugUiDump() }, modifier = Modifier.weight(1f)) {
                                    Text(if (s.isZh) "抓取 UI 树" else "Dump UI Tree")
                                }
                                OutlinedButton(onClick = { viewModel.testWakeUpScreen() }, modifier = Modifier.weight(1f)) {
                                    Text(s.testWake)
                                }
                            }
                        }
                    }

                    // Interactive QuickJS REPL
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("QuickJS `utils` REPL", fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(
                                value = replCode,
                                onValueChange = { replCode = it },
                                modifier = Modifier.fillMaxWidth(),
                                maxLines = 6,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                            Button(
                                onClick = { viewModel.runDebugJs(replCode) },
                                enabled = !isDebugRunning,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (s.isZh) "执行 JS 片段" else "Eval JS Snippet")
                            }
                        }
                    }

                    // Termux Bridge Quick Tester
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (s.isZh) "Termux 桥接测试" else "Termux Bridge Tester", fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(
                                value = termuxCmd,
                                onValueChange = { termuxCmd = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                            OutlinedButton(
                                onClick = { viewModel.runDebugTermux(termuxCmd) },
                                enabled = !isDebugRunning,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (s.isZh) "在 Termux 中运行" else "Run in Termux")
                            }
                        }
                    }

                    if (debugOutput.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Output", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    IconButton(onClick = { clipboard.setText(AnnotatedString(debugOutput)) }) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = s.copy)
                                    }
                                }
                                Text(
                                    text = debugOutput.take(4000),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }

                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = logFilter,
                            onValueChange = { logFilter = it },
                            placeholder = { Text(if (s.isZh) "过滤 tag/关键字..." else "Filter tag/text...") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        IconButton(onClick = {
                            val dump = logs.joinToString("\n") { "[${it.timestamp} ${it.level}/${it.tag}] ${it.message}" }
                            clipboard.setText(AnnotatedString(dump))
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ALL", "I", "W", "E").forEach { lvl ->
                            FilterChip(
                                selected = logLevelFilter == lvl,
                                onClick = { logLevelFilter = lvl },
                                label = { Text(lvl) }
                            )
                        }
                    }
                    val filtered = logs.asReversed().filter { entry ->
                        (logLevelFilter == "ALL" || entry.level == logLevelFilter) &&
                            (logFilter.isBlank() ||
                                entry.tag.contains(logFilter, ignoreCase = true) ||
                                entry.message.contains(logFilter, ignoreCase = true))
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(filtered) { l ->
                            Text(
                                text = "[${l.timestamp} ${l.level}/${l.tag}] ${l.message}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }
        }
    }

    editingScript?.let { sc ->
        var name by remember(sc) { mutableStateOf(sc.name) }
        var desc by remember(sc) { mutableStateOf(sc.description) }
        var mode by remember(sc) { mutableStateOf(sc.executionMode) }
        var code by remember(sc) { mutableStateOf(sc.code) }

        AlertDialog(
            onDismissRequest = { editingScript = null },
            title = { Text(s.editCode) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") })
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") })
                    OutlinedTextField(value = mode, onValueChange = { mode = it }, label = { Text("Mode (foreground / virtual_on_demand)") })
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("JS Code (utils.*)") },
                        maxLines = 10
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.saveScript(name, desc, code, mode)
                    editingScript = null
                }) { Text(s.save) }
            },
            dismissButton = { TextButton(onClick = { editingScript = null }) { Text(s.cancel) } }
        )
    }

    viewingSkill?.let { (name, content) ->
        AlertDialog(
            onDismissRequest = { viewingSkill = null },
            title = { Text("Skill: $name") },
            text = { Text(content, fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
            confirmButton = { TextButton(onClick = { viewingSkill = null }) { Text(s.close) } }
        )
    }
}
