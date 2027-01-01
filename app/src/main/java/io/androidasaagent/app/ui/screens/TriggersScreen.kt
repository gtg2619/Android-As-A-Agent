package io.androidasaagent.app.ui.screens

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.androidasaagent.app.triggers.AgentNotificationListenerService
import io.androidasaagent.app.triggers.TriggerActionType
import io.androidasaagent.app.triggers.TriggerType
import io.androidasaagent.app.ui.MainViewModel
import io.androidasaagent.app.ui.i18n.LocalStrings

@Composable
fun TriggersScreen(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val context = LocalContext.current
    val triggers by viewModel.triggers.collectAsState()
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add Trigger")
            }
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (s.isZh) "通知监听触发服务" else "Notification Trigger Service",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (AgentNotificationListenerService.isConnected) {
                                if (s.isZh) "已连接 · 可按包名/关键词自动触发" else "Connected · Ready"
                            } else {
                                if (s.isZh) "未授权 · 点击右侧开启通知读取权限" else "Not granted · Enable to trigger on notifications"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) {
                        Text(if (s.isZh) "权限" else "Grant")
                    }
                }
            }

            if (triggers.isEmpty()) {
                Text(
                    if (s.isZh) "暂无自动化触发器。点击右下角 + 添加定时（INTERVAL / DAILY_TIME）、通知或充电/Wi-Fi 事件触发规则。" else "No triggers yet. Tap + to create interval, daily time, notification, charging, or Wi-Fi rules.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp)
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(triggers, key = { it.id }) { t ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(t.name, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "${t.type.name}(${t.condition.ifBlank { "*" }}) → ${t.actionType.name}: ${t.actionTarget}",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Switch(checked = t.enabled, onCheckedChange = { viewModel.toggleTrigger(t.id, it) })
                                }
                                if (t.lastResult.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "Fired ${t.triggerCount}x · ${t.lastResult}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = { viewModel.testFireTrigger(t.id) }) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                                        Text(if (s.isZh) "测试触发" else "Test")
                                    }
                                    IconButton(onClick = { viewModel.deleteTrigger(t.id) }) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var type by remember { mutableStateOf(TriggerType.INTERVAL) }
        var condition by remember { mutableStateOf("60") }
        var actionType by remember { mutableStateOf(TriggerActionType.RUN_SCRIPT) }
        var target by remember { mutableStateOf("wake_and_inspect") }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (s.isZh) "新建自动化触发器" else "New Trigger") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(if (s.isZh) "名称" else "Name") })
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(TriggerType.entries) { tt ->
                            FilterChip(
                                selected = type == tt,
                                onClick = {
                                    type = tt
                                    condition = when (tt) {
                                        TriggerType.INTERVAL -> "60"
                                        TriggerType.DAILY_TIME -> "08:30"
                                        TriggerType.NOTIFICATION -> "|验证码"
                                        else -> ""
                                    }
                                },
                                label = { Text(tt.name, fontSize = 11.sp) }
                            )
                        }
                    }
                    if (type == TriggerType.INTERVAL || type == TriggerType.DAILY_TIME || type == TriggerType.NOTIFICATION) {
                        val hint = when (type) {
                            TriggerType.INTERVAL -> if (s.isZh) "间隔分钟数 (如 30)" else "Minutes (e.g. 30)"
                            TriggerType.DAILY_TIME -> "HH:mm (e.g. 08:30)"
                            else -> "pkg|keyword (e.g. com.tencent.mm|重要)"
                        }
                        OutlinedTextField(value = condition, onValueChange = { condition = it }, label = { Text(hint) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TriggerActionType.entries.forEach { at ->
                            FilterChip(
                                selected = actionType == at,
                                onClick = { actionType = at },
                                label = { Text(at.name, fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = target,
                        onValueChange = { target = it },
                        label = { Text(if (actionType == TriggerActionType.RUN_SCRIPT) "Script Name" else "Agent Prompt") }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveTrigger(name, type, condition, actionType, target)
                        showAdd = false
                    },
                    enabled = target.isNotBlank()
                ) { Text(s.save) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(s.cancel) } }
        )
    }
}
