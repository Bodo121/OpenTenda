package dev.bodo121.opentenda.ui

import androidx.activity.ComponentActivity
import android.os.Bundle
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bodo121.opentenda.data.ConfigParser
import dev.bodo121.opentenda.ui.theme.OpenTendaTheme

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OpenTendaTheme { OpenTendaApp(this) } }
    }
}

private enum class Screen(val label: String) {
    Nodes("Nodes"), Settings("Settings"), Passwords("Passwords"), Console("Console"), Tools("Tools"), Setup("Setup")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenTendaApp(activity: FragmentActivity, vm: OpenTendaViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    var screen by remember { mutableStateOf(Screen.Nodes) }
    var showAdd by remember { mutableStateOf(false) }
    var showReboot by remember { mutableStateOf(false) }
    Scaffold(
        topBar = { TopAppBar(title = { Text("OpenTenda") }, actions = {
            TextButton(onClick = vm::refresh) { Text("Refresh") }
        }) },
        bottomBar = {
            NavigationBar {
                Screen.entries.forEach { item ->
                    NavigationBarItem(selected = screen == item, onClick = { screen = item },
                        icon = {}, label = { Text(item.label) })
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.error != null) {
                Text(state.error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
            }
            when (screen) {
                Screen.Nodes -> NodesScreen(state, vm, { showAdd = true }, { showReboot = true })
                Screen.Settings -> SettingsScreen(state, vm, activity)
                Screen.Passwords -> PasswordsScreen(state, vm, activity)
                Screen.Console -> ConsoleScreen(state, vm)
                Screen.Tools -> ToolsScreen(state, vm)
                Screen.Setup -> SetupScreen(state, vm)
            }
        }
    }
    if (showAdd) AddNodeDialog(onDismiss = { showAdd = false }, onSave = { n, ip, user, pass ->
        vm.addNode(n, ip, user, pass); showAdd = false
    })
    if (showReboot) AlertDialog(
        onDismissRequest = { showReboot = false },
        title = { Text("Reboot node?") },
        text = { Text("The router will disconnect temporarily. Only continue when you can tolerate losing network access.") },
        confirmButton = { TextButton(onClick = { vm.reboot(); showReboot = false }) { Text("Reboot") } },
        dismissButton = { TextButton(onClick = { showReboot = false }) { Text("Cancel") } }
    )
}

@Composable
private fun NodesScreen(state: OpenTendaState, vm: OpenTendaViewModel, add: () -> Unit, reboot: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = add) { Text("Add node") }
            Button(onClick = vm::refresh) { Text("Refresh") }
            Button(onClick = vm::scanNodes, enabled = !state.scanningNodes) { Text(if (state.scanningNodes) "Scanning…" else "Discover nodes") }
            Button(onClick = vm::detectMainNodeCandidates, enabled = !state.detectingMainNode && state.nodes.isNotEmpty()) { Text(if (state.detectingMainNode) "Detecting…" else "Detect main node") }
            Button(onClick = reboot, enabled = state.connected) { Text("Reboot & recover") }
        }
        state.nodes.forEach { node ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(node.name, style = MaterialTheme.typography.titleMedium)
                    Text("${node.host}:${node.port}")
                    Text(if (state.connected && state.activeNodeId == node.id) "ONLINE" else "OFFLINE / NOT SELECTED",
                        color = if (state.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Text(if (node.isMainOverride == true) "MAIN (manual override)" else "Satellite / role not confirmed")
                    Row {
                        TextButton(onClick = { vm.selectNode(node.id) }) { Text("Connect / Select") }
                        TextButton(onClick = { vm.markMainNode(node.id) }, enabled = node.isMainOverride != true) { Text("Set main") }
                    }
                }
            }
        }
        if (state.nodes.isEmpty()) Text("No nodes yet. Add a router IP and Telnet credentials to begin.")
        if (state.mainNodeCandidates.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Main-node evidence ranking (heuristic)", style = MaterialTheme.typography.titleMedium)
                    state.mainNodeCandidates.forEach { candidate ->
                        val node = state.nodes.firstOrNull { it.id == candidate.evidence.nodeId }
                        Text((node?.name ?: "Node " + candidate.evidence.nodeId) + " · score " + candidate.score)
                        candidate.reasons.forEach { reason -> Text("• " + reason, style = MaterialTheme.typography.bodySmall) }
                        TextButton(onClick = { vm.markMainNode(candidate.evidence.nodeId) }) { Text("Designate as main") }
                    }
                }
            }
        }
        if (state.discoveredNodes.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("Discovered Telnet devices", style = MaterialTheme.typography.titleMedium)
                    state.discoveredNodes.forEach { Text("${it.host}:23 — add credentials manually") }
                }
            }
        }
        state.status?.let { Card { Text(it, Modifier.padding(12.dp)) } }
        state.monitorOutput?.let { Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text("Live interface & network monitor", style = MaterialTheme.typography.titleMedium)
            Text(it)
        } } }
        Text("Monitoring refreshes every 10 seconds while a node is selected. Local LAN only.")
    }
}

@Composable
private fun AddNodeDialog(onDismiss: () -> Unit, onSave: (String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf("Tenda node") }
    var host by remember { mutableStateOf("192.168.0.1") }
    var username by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Add Tenda node") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") })
                OutlinedTextField(host, { host = it }, label = { Text("LAN IP address") })
                OutlinedTextField(username, { username = it }, label = { Text("Telnet username") })
                OutlinedTextField(password, { password = it }, label = { Text("Telnet password") }, visualTransformation = PasswordVisualTransformation())
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, host, username, password) }, enabled = name.isNotBlank() && host.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun SettingsScreen(state: OpenTendaState, vm: OpenTendaViewModel, activity: FragmentActivity) {
    var filter by remember { mutableStateOf("") }
    var meshConfirmation by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter all live keys") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::previewChanges, enabled = state.pending.isNotEmpty()) { Text("Preview diff") }
            Button(onClick = vm::saveChanges, enabled = state.pending.isNotEmpty()) { Text("Save + verify + rollback") }
            Button(onClick = vm::applyChangesToAllNodes, enabled = state.pending.isNotEmpty() && !state.transactionBusy) { Text("Apply to all nodes") }
        }
        if (state.meshConfirmationRequired) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Coordinated mesh change confirmation", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(meshConfirmation, { meshConfirmation = it }, Modifier.fillMaxWidth(), label = { Text("Type APPLY MESH CHANGE") })
                    Button(onClick = { vm.confirmMeshOperation(meshConfirmation); meshConfirmation = "" }) { Text("Confirm mesh operation") }
                }
            }
        }
        state.transactionReport?.let { Card(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(10.dp)) } }
        val grouped = state.config.entries.filter { it.key.contains(filter, true) }.groupBy { settingCategory(it.key) }.toSortedMap()
        LazyColumn {
            grouped.forEach { (category, entries) ->
                item { Text(category, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }
                items(entries.sortedBy { it.key }) { (key, value) ->
                    val secret = ConfigParser.secretKeys(mapOf(key to value)).isNotEmpty()
                    val meta = vm.metadataFor(key, value)
                    if (secret && !state.showSecrets) SettingRow(key, "••••••••", "••••••••", meta) { }
                    else SettingRow(key, value, state.pending[key] ?: value, meta) { vm.setPending(key, it) }
                }
            }
        }
        if (state.config.keys.any { ConfigParser.secretKeys(mapOf(it to "" )).isNotEmpty() } && !state.showSecrets) {
            TextButton(onClick = { vm.requestSecretReveal(activity) }) { Text("Authenticate to reveal credentials") }
        }
    }
}

@Composable
private fun SettingRow(key: String, original: String, edited: String, meta: dev.bodo121.opentenda.data.KeyMetadata, onChange: (String) -> Unit) {
    var expanded by remember(key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(meta.label, style = MaterialTheme.typography.labelLarge)
        Text(key, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(meta.type.uppercase() + " · RISK: " + meta.risk.uppercase(), style = MaterialTheme.typography.labelSmall)
        meta.help?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (meta.maybeInactive) Text("This key prefix may be inactive on this firmware.", color = MaterialTheme.colorScheme.tertiary)
        when {
            meta.type.equals("toggle", true) -> {
                val choices = original == "on" || original == "off"
                Row {
                    Text(edited)
                    Spacer(Modifier.weight(1f))
                    Switch(checked = edited == "1" || edited.equals("on", true) || edited.equals("true", true),
                        onCheckedChange = { onChange(if (choices) if (it) "on" else "off" else if (it) "1" else "0") })
                }
            }
            meta.type.equals("select", true) && meta.options.isNotEmpty() -> {
                Button(onClick = { expanded = true }) { Text(edited.ifBlank { "Choose value" }) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    meta.options.forEach { option ->
                        DropdownMenuItem(text = { Text(option) }, onClick = { onChange(option); expanded = false })
                    }
                }
            }
            meta.type.equals("number", true) -> {
                OutlinedTextField(
                    value = edited,
                    onValueChange = { candidate ->
                        val number = candidate.toDoubleOrNull()
                        if (candidate.isEmpty() || (number != null &&
                            (meta.minimum == null || number >= meta.minimum) &&
                            (meta.maximum == null || number <= meta.maximum))) onChange(candidate)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("Value" + (meta.minimum?.let { " · min " + it } ?: "") + (meta.maximum?.let { " · max " + it } ?: "")) }
                )
            }
            dev.bodo121.opentenda.data.VirtualServerRule.parse(edited) != null ->
                VirtualServerEditor(edited, onChange)
            dev.bodo121.opentenda.data.StaticDhcpEntry.parse(edited) != null ->
                StaticDhcpEditor(edited, onChange)
            dev.bodo121.opentenda.data.ClientRemark.parse(edited) != null ->
                ClientRemarkEditor(edited, onChange)
            meta.type.equals("structured", true) || original.contains(';') || original.contains('\t') ->
                StructuredValueEditor(edited, onChange)
            else -> OutlinedTextField(value = edited, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
                singleLine = true, label = { Text("Value") })
        }
        Divider()
    }
}

@Composable
private fun VirtualServerEditor(raw: String, onChange: (String) -> Unit) {
    val rule = dev.bodo121.opentenda.data.VirtualServerRule.parse(raw) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text("Enabled")
            Spacer(Modifier.weight(1f))
            Switch(checked = rule.enabled == "1" || rule.enabled.equals("on", true),
                onCheckedChange = { onChange(rule.copy(enabled = if (it) "1" else "0").encode()) })
        }
        OutlinedTextField(rule.externalPorts, { onChange(rule.copy(externalPorts = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("External port(s)") })
        OutlinedTextField(rule.internalPorts, { onChange(rule.copy(internalPorts = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Internal port(s)") })
        OutlinedTextField(rule.address, { onChange(rule.copy(address = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Destination LAN IP") })
        OutlinedTextField(rule.protocol, { onChange(rule.copy(protocol = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Protocol") })
        OutlinedTextField(rule.name, { onChange(rule.copy(name = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Rule name") })
    }
}

@Composable
private fun StaticDhcpEditor(raw: String, onChange: (String) -> Unit) {
    val entry = dev.bodo121.opentenda.data.StaticDhcpEntry.parse(raw) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text("Reservation enabled")
            Spacer(Modifier.weight(1f))
            Switch(checked = entry.enabled == "1" || entry.enabled.equals("on", true),
                onCheckedChange = { onChange(entry.copy(enabled = if (it) "1" else "0").encode()) })
        }
        OutlinedTextField(entry.mac, { onChange(entry.copy(mac = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("MAC address") })
        OutlinedTextField(entry.ip, { onChange(entry.copy(ip = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Reserved IPv4 address") })
    }
}

@Composable
private fun ClientRemarkEditor(raw: String, onChange: (String) -> Unit) {
    val remark = dev.bodo121.opentenda.data.ClientRemark.parse(raw) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(remark.mac, {}, Modifier.fillMaxWidth(), readOnly = true, label = { Text("Client MAC") })
        OutlinedTextField(remark.name, { onChange(remark.copy(name = it).encode()) }, Modifier.fillMaxWidth(), label = { Text("Device remark") })
    }
}

@Composable
private fun StructuredValueEditor(raw: String, onChange: (String) -> Unit) {
    val delimiter = if (raw.contains(';')) ";" else "\t"
    var fields by remember(raw, delimiter) { mutableStateOf(raw.split(delimiter).toMutableList()) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Structured fields — original separators are preserved", style = MaterialTheme.typography.labelSmall)
        fields.forEachIndexed { index, field ->
            OutlinedTextField(
                value = field,
                onValueChange = { updated ->
                    val next = fields.toMutableList()
                    next[index] = updated
                    fields = next
                    onChange(next.joinToString(delimiter))
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Field " + (index + 1)) }
            )
        }
    }
}

private fun settingCategory(key: String): String = when {
    key.startsWith("wl2g", true) -> "2.4 GHz wireless"
    key.startsWith("wl5g", true) -> "5 GHz wireless"
    key.contains("mesh", true) -> "Mesh & roaming"
    key.startsWith("sys.", true) -> "System"
    key.startsWith("wan", true) || key.startsWith("lan", true) || key.startsWith("dhcp", true) -> "Network & DHCP"
    key.startsWith("qos", true) || key.startsWith("adv.", true) || key.startsWith("upnp", true) -> "Services & QoS"
    key.contains("filter", true) || key.contains("fence", true) -> "Firewall & filtering"
    else -> "Other settings"
}

@Composable
private fun PasswordsScreen(state: OpenTendaState, vm: OpenTendaViewModel, activity: FragmentActivity) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Passwords & accounts", style = MaterialTheme.typography.titleLarge)
        Text("Credentials are masked by default. Local backups also contain sensitive settings.")
        Row {
            Button(onClick = { vm.requestSecretReveal(activity) }, enabled = !state.showSecrets) { Text("Authenticate to reveal") }
            TextButton(onClick = vm::maskSecrets, enabled = state.showSecrets) { Text("Mask") }
        }
        val keys = state.config.keys.filter { ConfigParser.secretKeys(mapOf(it to "" )).isNotEmpty() }.sorted()
        LazyColumn {
            items(keys) { key ->
                Text("$key: " + if (state.showSecrets) state.config[key].orEmpty() else "••••••••")
                Divider()
            }
        }
        if (keys.isEmpty()) Text("Connect to a node to discover credential keys automatically.")
    }
}

@Composable
private fun ConsoleScreen(state: OpenTendaState, vm: OpenTendaViewModel) {
    var command by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(command, { command = it }, Modifier.fillMaxWidth(), label = { Text("BusyBox command") })
        Button(onClick = { vm.runCommand(command) }, enabled = command.isNotBlank()) { Text("Run") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("cfm --help 2>&1", "iwpriv wlan0", "cat /proc/wlan0/mesh_pathsel_routetable", "ps").forEach {
                TextButton(onClick = { command = it }) { Text(it.take(12)) }
            }
        }
        Text(state.consoleOutput ?: "Command output appears here.")
    }
}

@Composable
private fun ToolsScreen(state: OpenTendaState, vm: OpenTendaViewModel) {
    var confirmRestore by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Diagnostics & persistence", style = MaterialTheme.typography.titleLarge)
        Button(onClick = { vm.runCommand("iwpriv wlan0") }) { Text("List wireless MIBs") }
        Button(onClick = { vm.runCommand("cat /proc/hybrid_steering/enable 2>/dev/null") }) { Text("Read band steering") }
        Button(onClick = { vm.runCommand("iptables -L -n -v") }) { Text("View iptables rules") }
        Button(onClick = { vm.runCommand("route -n") }) { Text("View routes") }
        Button(onClick = { vm.runCommand("brctl show") }) { Text("View bridges") }
        Button(onClick = { vm.runCommand("ps") }) { Text("Processes") }
        Button(onClick = { vm.runCommand("top -b -n 1") }) { Text("Top snapshot") }
        Button(onClick = { vm.runCommand("free") }) { Text("Memory") }
        Button(onClick = { vm.runCommand("dmesg") }) { Text("Kernel log") }
        Button(onClick = vm::findApplyCommands) { Text("Find apply command strings") }
        Button(onClick = { confirmRestore = true }) { Text("Restore latest safe backup") }
        var bootLabel by remember { mutableStateOf("Volatile tweak") }
        var bootCommand by remember { mutableStateOf("") }
        var undoCommand by remember { mutableStateOf("") }
        OutlinedTextField(bootLabel, { bootLabel = it }, Modifier.fillMaxWidth(), label = { Text("Boot profile label") })
        OutlinedTextField(bootCommand, { bootCommand = it }, Modifier.fillMaxWidth(), label = { Text("Apply command") })
        OutlinedTextField(undoCommand, { undoCommand = it }, Modifier.fillMaxWidth(), label = { Text("Undo command") })
        Button(onClick = { vm.saveBootProfile(bootCommand, undoCommand, bootLabel); bootCommand = ""; undoCommand = "" }) { Text("Save volatile boot command") }
        state.bootProfile.forEachIndexed { index, item ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text(item.label)
                    Text(item.command)
                    TextButton(onClick = { vm.runBootProfileUndo(index) }) { Text("Undo and remove") }
                }
            }
        }
        state.diagnostics?.let { Text(it) }
        Text("Experimental boot hooks are unverified. Never write directly to /dev/mtd* or run firmware tools.")
    }
    if (confirmRestore) AlertDialog(
        onDismissRequest = { confirmRestore = false },
        title = { Text("Restore latest backup?") },
        text = { Text("This restores safe differing configuration keys from the latest encrypted backup. Mesh identity, system role and danger-tier keys are excluded. A pre-restore snapshot is used for automatic rollback.") },
        confirmButton = { TextButton(onClick = { confirmRestore = false; vm.restoreLatestBackup() }) { Text("Restore") } },
        dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel") } }
    )
}

@Composable
private fun SetupScreen(state: OpenTendaState, vm: OpenTendaViewModel) {
    var setTemplate by remember { mutableStateOf("cfm set {k} {v}") }
    var commitTemplate by remember { mutableStateOf("cfm commit") }
    var reloadCommands by remember { mutableStateOf("cfm post netctrl 4?op=1\ncfm post netctrl wifi?op=1") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("First-run command detection", style = MaterialTheme.typography.titleLarge)
        Button(onClick = vm::detectSyntax) { Text("Detect syntax (cfm + --help)") }
        state.diagnostics?.let { Text(it) }
        OutlinedTextField(setTemplate, { setTemplate = it }, Modifier.fillMaxWidth(), label = { Text("Set template: {k}, {v}") })
        OutlinedTextField(commitTemplate, { commitTemplate = it }, Modifier.fillMaxWidth(), label = { Text("Commit command") })
        OutlinedTextField(reloadCommands, { reloadCommands = it }, Modifier.fillMaxWidth().height(120.dp), label = { Text("Reload commands (one per line)") })
        Button(onClick = { vm.saveCommandSettings(setTemplate, commitTemplate, reloadCommands.lines()) }) { Text("Save templates") }
        Button(onClick = vm::testApplyCandidates) { Text("Test unverified apply candidates") }
        Button(onClick = vm::testPersistence) { Text("Arm persistence test for saved keys") }
        Button(onClick = vm::verifyPersistenceAfterReconnect) { Text("Verify persistence after reconnect") }
        Text("Do not treat candidate commands as confirmed until the node's behavior is observed.")
    }
}
