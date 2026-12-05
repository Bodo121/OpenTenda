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
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.bodo121.opentenda.data.ConfigParser
import dev.bodo121.opentenda.data.InferredType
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
            Button(onClick = vm::refresh) { Text("Scan status") }
            Button(onClick = reboot, enabled = state.connected) { Text("Reboot") }
        }
        state.nodes.forEach { node ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(node.name, style = MaterialTheme.typography.titleMedium)
                    Text("${node.host}:${node.port}")
                    Text(if (state.connected && state.activeNodeId == node.id) "ONLINE" else "OFFLINE / NOT SELECTED",
                        color = if (state.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Text(if (node.isMainOverride == true) "MAIN (manual override)" else "UNKNOWN — role mapping is unconfirmed")
                    TextButton(onClick = { vm.selectNode(node.id) }) { Text("Connect / Select") }
                }
            }
        }
        if (state.nodes.isEmpty()) Text("No nodes yet. Add a router IP and Telnet credentials to begin.")
        state.status?.let { Card { Text(it, Modifier.padding(12.dp)) } }
        Text("Local LAN only. Connect the phone to the same network as the router.")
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
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text("Filter all live keys") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::previewChanges, enabled = state.pending.isNotEmpty()) { Text("Preview diff") }
            Button(onClick = vm::saveChanges, enabled = state.pending.isNotEmpty()) { Text("Save changes") }
            Button(onClick = { vm.saveChanges(commit = true) }, enabled = state.pending.isNotEmpty()) { Text("Save + commit") }
        }
        LazyColumn {
            items(state.config.entries.filter { it.key.contains(filter, true) }.sortedBy { it.key }) { (key, value) ->
                val secret = ConfigParser.secretKeys(mapOf(key to value)).isNotEmpty()
                if (secret && !state.showSecrets) {
                    SettingRow(key, "••••••••", "••••••••", { })
                } else {
                    SettingRow(key, value, state.pending[key] ?: value, { vm.setPending(key, it) })
                }
            }
        }
        if (state.config.keys.any { ConfigParser.secretKeys(mapOf(it to "" )).isNotEmpty() } && !state.showSecrets) {
            TextButton(onClick = { vm.requestSecretReveal(activity) }) { Text("Authenticate to reveal credentials") }
        }
    }
}

@Composable
private fun SettingRow(key: String, original: String, edited: String, onChange: (String) -> Unit) {
    val type = ConfigParser.inferType(original)
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Text(key, style = MaterialTheme.typography.labelLarge)
        when (type) {
            InferredType.TOGGLE -> {
                val choices = original == "on" || original == "off"
                Row {
                    Text(edited)
                    Spacer(Modifier.weight(1f))
                    Switch(checked = edited == "1" || edited.equals("on", true) || edited.equals("true", true),
                        onCheckedChange = { onChange(if (choices) if (it) "on" else "off" else if (it) "1" else "0") })
                }
            }
            else -> OutlinedTextField(edited, onChange, Modifier.fillMaxWidth(), singleLine = type != InferredType.STRUCTURED)
        }
        Divider()
    }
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
