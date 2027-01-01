package io.androidasaagent.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.androidasaagent.app.ui.MainViewModel
import io.androidasaagent.app.ui.i18n.LocalStrings

/**
 * Structured Ports Dashboard:
 * - Top 2x2 live status tile grid (ADB / MCP / SSHD / Watchdog+LAN Firewall)
 * - Segmented sub-views: Services | MCP Auth | SSH Keys
 */
@Composable
fun PortsScreen(viewModel: MainViewModel) {
    val s = LocalStrings.current
    val status by viewModel.portStatus.collectAsState()
    val keys by viewModel.authorizedKeys.collectAsState()
    val banner by viewModel.statusBanner.collectAsState()
    val clipboard = LocalClipboardManager.current

    var subTab by remember { mutableIntStateOf(0) } // 0=Services, 1=MCP, 2=SSH Keys
    var adbEnabled by remember { mutableStateOf(viewModel.config.adbEnabled) }
    var sshdEnabled by remember { mutableStateOf(viewModel.config.sshdEnabled) }
    var agentEnabled by remember { mutableStateOf(viewModel.config.agentPortEnabled) }
    var newKeyText by remember { mutableStateOf("") }
    var mcpToken by remember { mutableStateOf(viewModel.config.mcpToken) }
    var showToken by remember { mutableStateOf(false) }

    val ip = status?.lanIp ?: "127.0.0.1"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // LAN IP & Refresh Header Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "LAN IP: $ip · ${if (status?.lanFirewallActive == true) "AAA_LAN_GUARD ✓" else "Firewall off"}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(onClick = { viewModel.refreshPorts() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh")
            }
        }

        // Structured 2x2 Status Dashboard Tiles
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PortTile("ADB (LAN)", ":${viewModel.config.adbPort}", status?.adbListening == true, Modifier.weight(1f))
                PortTile("MCP (LAN)", ":${viewModel.config.agentPort}", status?.agentListening == true, Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PortTile("SSHD (0.0.0.0)", ":${viewModel.config.sshdPort} · ${keys.size} key", status?.sshdListening == true, Modifier.weight(1f))
                PortTile("Watchdog", if (status?.serviceDInstalled == true) "service.d ✓" else "not set", status?.watchdogRunning == true, Modifier.weight(1f))
            }
        }

        if (banner.isNotBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(banner, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        // Segmented Tabs
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = subTab == 0, onClick = { subTab = 0 }, label = { Text(if (s.isZh) "服务与守护" else "Services") })
            FilterChip(selected = subTab == 1, onClick = { subTab = 1 }, label = { Text("MCP Token") })
            FilterChip(selected = subTab == 2, onClick = { subTab = 2 }, label = { Text(if (s.isZh) "SSH 公钥 (${keys.size})" else "SSH Keys (${keys.size})") })
        }

        when (subTab) {
            0 -> Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PortSwitchRow("ADB TCP (LAN)", "adb connect $ip:${viewModel.config.adbPort}", adbEnabled) { adbEnabled = it }
                    PortSwitchRow("Agent MCP (LAN)", "http://$ip:${viewModel.config.agentPort}/mcp", agentEnabled) { agentEnabled = it }
                    PortSwitchRow("SSHD (0.0.0.0 Pubkey)", "ssh -p ${viewModel.config.sshdPort} root@$ip", sshdEnabled) { sshdEnabled = it }

                    if (status?.sshdBackend == "not-installed") {
                        OutlinedButton(onClick = { viewModel.bootstrapTermuxSshd() }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (s.isZh) "通过 Termux 安装 OpenSSH 后端" else "Install Termux OpenSSH")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                viewModel.config.adbEnabled = adbEnabled
                                viewModel.config.sshdEnabled = sshdEnabled
                                viewModel.config.agentPortEnabled = agentEnabled
                                viewModel.installOrSyncWatchdog()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) { Text(s.syncWatchdog) }
                        OutlinedButton(onClick = { viewModel.uninstallWatchdog() }, shape = RoundedCornerShape(10.dp)) {
                            Text(s.uninstall)
                        }
                    }
                }
            }

            1 -> Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Streamable HTTP / SSE MCP Endpoint", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("POST http://$ip:${viewModel.config.agentPort}/mcp", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Text("GET  http://$ip:${viewModel.config.agentPort}/mcp/sse", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = "Authorization: Bearer ${if (showToken) mcpToken else mcpToken.take(10) + "••••••••"}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showToken = !showToken }) { Text(if (showToken) s.hide else s.show) }
                        Button(onClick = { clipboard.setText(AnnotatedString(mcpToken)) }) { Text(s.copyToken) }
                        OutlinedButton(onClick = { mcpToken = viewModel.regenerateToken() }) { Text(s.reset) }
                    }
                }
            }

            else -> Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (s.isZh) "已授权公钥 (${keys.size})" else "Authorized Public Keys (${keys.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    keys.forEach { k ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = k.take(44) + if (k.length > 44) "..." else "",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { viewModel.removeSshKey(k) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newKeyText,
                        onValueChange = { newKeyText = it },
                        label = { Text("ssh-ed25519 / ssh-rsa ...") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )
                    Button(
                        onClick = {
                            if (newKeyText.isNotBlank()) {
                                viewModel.addSshKey(newKeyText)
                                newKeyText = ""
                            }
                        },
                        enabled = newKeyText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) { Text(s.addKey) }
                }
            }
        }
    }
}

@Composable
private fun PortTile(title: String, detail: String, active: Boolean, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (active) Color(0xFF22C55E).copy(alpha = 0.35f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
        ),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "●",
                    color = if (active) Color(0xFF22C55E) else Color(0xFFEF4444),
                    fontSize = 12.sp
                )
                Spacer(Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PortSwitchRow(title: String, cmd: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
