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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.androidasaagent.app.ui.MainViewModel
import io.androidasaagent.app.ui.i18n.LocalStrings

@Composable
fun McpClientsScreen(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val servers by viewModel.mcpServers.collectAsState()
    val banner by viewModel.statusBanner.collectAsState()
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { showAdd = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add MCP Server")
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
            if (banner.isNotBlank()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(banner, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (servers.isEmpty()) {
                Text(
                    if (s.isZh) "暂无外部 MCP Server。点击 + 挂载 PC 或云端 Streamable HTTP MCP 端点（局域网地址自动直连，公网地址自动走代理），同步后工具将自动注入 Agent 工具链。" else "No external MCP servers configured. Tap + to connect a Streamable HTTP MCP server; discovered tools are automatically exposed to the Agent.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp)
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(servers, key = { it.id }) { srv ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(srv.name, fontWeight = FontWeight.SemiBold)
                                        Text(srv.url, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            srv.lastSyncStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(checked = srv.enabled, onCheckedChange = { viewModel.toggleMcpServer(srv.id, it) })
                                }
                                if (srv.tools.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = srv.tools.joinToString(", ") { it.name },
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { viewModel.syncMcpServer(srv.id) }) {
                                        Icon(Icons.Default.Sync, contentDescription = null)
                                        Text(if (s.isZh) " 同步工具" else " Sync")
                                    }
                                    IconButton(onClick = { viewModel.deleteMcpServer(srv.id) }) {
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
        var url by remember { mutableStateOf("http://192.168.1.100:3000/mcp") }
        var token by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (s.isZh) "连接外部 MCP Server" else "Connect MCP Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(if (s.isZh) "名称 (如 desktop)" else "Name") })
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Streamable HTTP URL") })
                    OutlinedTextField(value = token, onValueChange = { token = it }, label = { Text("Bearer Token (Optional)") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addMcpServer(name.ifBlank { "remote" }, url, token)
                        showAdd = false
                    },
                    enabled = url.startsWith("http")
                ) { Text(s.save) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(s.cancel) } }
        )
    }
}
