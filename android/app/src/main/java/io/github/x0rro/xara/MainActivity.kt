package io.github.x0rro.xara

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val accent = Color(0xFFF28C26)
            val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = accent) else lightColorScheme(primary = accent)
            MaterialTheme(colorScheme = scheme) { App() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("xara", "Web UI", "Received", "Log")
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(titles[tab]) }, actions = {
                if (tab == 2) ReceivedActions()
                if (tab == 3) LogActions()
            })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.SettingsInputAntenna, null) }, label = { Text("Modem") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.GraphicEq, null) }, label = { Text("Web UI") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.ChatBubbleOutline, null) }, label = { Text("Received") })
                NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.AutoMirrored.Default.List, null) }, label = { Text("Log") })
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> ModemScreen()
                1 -> WebScreen()
                2 -> ReceivedScreen()
                else -> LogScreen()
            }
        }
    }
}

/** Keeps the device lists current as interfaces are plugged in and out. */
@Composable
fun rememberDevices(context: Context, inputs: Boolean): List<Device> {
    var devices by remember { mutableStateOf(AudioDevices.list(context, inputs)) }
    DisposableEffect(inputs) {
        val am = context.getSystemService(AudioManager::class.java)
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                devices = AudioDevices.list(context, inputs)
            }

            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                devices = AudioDevices.list(context, inputs)
            }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }
    return devices
}

/** USB serial adapters, kept current as they are plugged in and out. */
@Composable
fun rememberSerialPorts(context: Context): List<String> {
    var ports by remember { mutableStateOf(TrusdxPort.drivers(context).map(TrusdxPort::label)) }
    DisposableEffect(Unit) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                ports = TrusdxPort.drivers(context).map(TrusdxPort::label)
            }
        }
        val f = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(context, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(r) }
    }
    return ports
}

@Composable
fun ModemScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val running by Modem.running.collectAsState()
    val status by Modem.status.collectAsState()
    var call by remember { mutableStateOf(prefs.call) }
    var mode by remember { mutableStateOf(Mode.valueOf(prefs.mode)) }
    var ptt by remember { mutableStateOf(Ptt.valueOf(prefs.ptt)) }
    var rigctld by remember { mutableStateOf(prefs.rigctld) }
    var rigModel by remember { mutableStateOf(prefs.rigModel.toString()) }
    var rigBaud by remember { mutableStateOf(prefs.rigBaud.toString()) }
    var lead by remember { mutableIntStateOf(prefs.pttLeadMs) }
    var pttRts by remember { mutableStateOf(prefs.rigPttRts) }
    var picking by remember { mutableStateOf(false) }
    var rigLabel by remember { mutableStateOf("") }
    LaunchedEffect(rigModel, ptt) {
        if (ptt == Ptt.HAMLIB) rigLabel = withContext(Dispatchers.IO) {
            HamlibModels.all(); HamlibModels.label(rigModel.toIntOrNull() ?: 0)
        }
    }
    if (picking) RadioPicker({ picking = false }) { id ->
        rigModel = id.toString()
        rigBaud = HamlibModels.baudFor(id, rigBaud.toIntOrNull() ?: 38400).toString()
        if (id == RadioPreset.QMX_MODEL) pttRts = false // the QMX keys over CAT, not RTS
        picking = false
    }
    val rigStatus by RigControl.status.collectAsState()
    val rigConnected by RigControl.connected.collectAsState()
    var tuneKhz by remember { mutableStateOf("") }
    var drive by remember { mutableIntStateOf(prefs.driveDb) }
    var latency by remember { mutableIntStateOf(prefs.audioLatencyMs) }
    var lan by remember { mutableStateOf(prefs.lan) }
    var uiControl by remember { mutableStateOf(prefs.uiControl) }
    var allowBuiltIn by remember { mutableStateOf(prefs.allowBuiltIn) }
    var monitor by remember { mutableStateOf(prefs.monitor) }
    var registered by remember { mutableStateOf(prefs.registered) }
    var gateways by remember { mutableStateOf(prefs.gateways) }
    var monitorFrames by remember { mutableStateOf(prefs.monitorFrames) }
    var monitorCalls by remember { mutableStateOf(prefs.monitorCalls) }
    var debugLog by remember { mutableStateOf(prefs.debugLog) }
    var recordAudio by remember { mutableStateOf(prefs.recordAudio) }
    var hookup by remember { mutableStateOf(Hookup.valueOf(prefs.hookup)) }
    val serialPorts = rememberSerialPorts(context)
    var problem by remember { mutableStateOf<String?>(null) }
    val inputs = rememberDevices(context, true)
    val outputs = rememberDevices(context, false)
    var capture by remember { mutableIntStateOf(prefs.capture) }
    var playback by remember { mutableIntStateOf(prefs.playback) }
    // Default to a USB interface when nothing usable is chosen; without one, the phone's
    // speaker rather than the earpiece.
    LaunchedEffect(inputs, outputs) {
        if (inputs.none { it.id == capture }) capture = (inputs.firstOrNull { it.usb } ?: inputs.firstOrNull())?.id ?: 0
        if (outputs.none { it.id == playback }) {
            playback = (outputs.firstOrNull { it.usb } ?: outputs.firstOrNull { it.speaker } ?: outputs.firstOrNull())?.id ?: 0
        }
    }

    val start = {
        prefs.call = call; prefs.mode = mode.name; prefs.ptt = ptt.name; prefs.rigctld = rigctld
        prefs.rigModel = rigModel.toIntOrNull() ?: 1022; prefs.rigBaud = rigBaud.toIntOrNull() ?: 38400; prefs.pttLeadMs = lead; prefs.rigPttRts = pttRts
        prefs.driveDb = drive; prefs.audioLatencyMs = latency; prefs.lan = lan; prefs.uiControl = uiControl; prefs.allowBuiltIn = allowBuiltIn
        prefs.capture = capture; prefs.playback = playback
        prefs.monitor = monitor; prefs.monitorFrames = monitorFrames; prefs.monitorCalls = monitorCalls
        prefs.registered = registered; prefs.gateways = gateways
        prefs.debugLog = debugLog; prefs.recordAudio = recordAudio
        prefs.hookup = hookup.name
        // Hamlib: set radio, PTT and audio from the interface that is plugged in (as the Winlink icon does)
        if (hookup == Hookup.SOUND_CARD && ptt == Ptt.HAMLIB) RigControl.adapters(context).firstOrNull()?.let { dev ->
            if (RadioPreset.apply(context, prefs, dev)) {
                rigModel = prefs.rigModel.toString(); pttRts = prefs.rigPttRts
                capture = prefs.capture; playback = prefs.playback
            }
        }
        val builtIn = listOfNotNull(inputs.find { it.id == capture }, outputs.find { it.id == playback }).filter { it.builtIn }
        problem = when {
            hookup == Hookup.TRUSDX -> if (serialPorts.isEmpty()) "No USB serial adapter found. Plug in the (tr)uSDX." else null
            inputs.none { it.id == capture } || outputs.none { it.id == playback } -> "Choose an audio input and output."
            builtIn.isNotEmpty() && !allowBuiltIn ->
                "Not transmitting into ${builtIn.first().label}. Connect your radio's USB audio interface."
            else -> null
        }
        if (problem == null && hookup == Hookup.TRUSDX) {
            val driver = TrusdxPort.drivers(context).first()
            TrusdxPort.requestPermission(context, driver.device) { granted ->
                if (granted) Modem.start(context, prefs.config()) else problem = "USB access to the (tr)uSDX was not given."
            }
        } else if (problem == null && ptt == Ptt.HAMLIB) {
            // Open the radio (and its rigctld) first; the modem keys PTT through it
            RigControl.connect(context, prefs.rigModel, prefs.rigBaud, prefs.rigPttRts) { err ->
                if (err == null) Modem.start(context, prefs.config()) else problem = err
            }
        } else if (problem == null) {
            if (debugLog) {
                // What only the app knows: the devices by name and the volume the phone plays at.
                val am = context.getSystemService(AudioManager::class.java)
                val music = AudioManager.STREAM_MUSIC
                prefs.debugLogFile.appendText(
                    "android: start ${java.util.Date()}, in ${inputs.find { it.id == capture }?.label} ($capture), " +
                        "out ${outputs.find { it.id == playback }?.label} ($playback), media volume " +
                        "${am.getStreamVolume(music)}/${am.getStreamMaxVolume(music)}, drive $drive dB\n",
                )
            }
            Modem.start(context, prefs.config())
        }
    }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        if (got[Manifest.permission.RECORD_AUDIO] == true) start() else problem = "Microphone access is needed to hear the radio."
    }
    val editable = !running

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(if (running) Color(0xFF34C759) else Color.Gray, CircleShape))
                    Spacer(Modifier.size(8.dp))
                    Text(problem ?: status)
                }
                Button(
                    onClick = {
                        if (running) {
                            Modem.stop(context)
                            RigControl.disconnect()
                        } else {
                            val need = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
                            // A (tr)uSDX's audio comes over USB serial, so it needs no microphone access.
                            if (hookup == Hookup.TRUSDX ||
                                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            ) {
                                start()
                            } else {
                                micLauncher.launch(need.toTypedArray())
                            }
                        }
                    },
                    enabled = running || ModemConfig(call, mode, ptt, rigctld, drive, lan, uiControl, "", 0, 0, context.filesDir).callValid,
                    colors = if (running) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors(),
                ) { Text(if (running) "Stop" else "Start") }
            }
        }

        Section("Station")
        OutlinedTextField(
            call, { call = it.uppercase() }, Modifier.fillMaxWidth(), enabled = editable, label = { Text("Call sign") },
            singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
        )
        Choice("Mode", Mode.entries, mode, { it.label }, editable) { mode = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("TX drive  $drive dB", Modifier.weight(1f))
            TextButton({ drive = (drive - 1).coerceAtLeast(-30) }, enabled = editable) { Text("−") }
            TextButton({ drive = (drive + 1).coerceAtMost(0) }, enabled = editable) { Text("+") }
        }
        Toggle("High Speed", registered, editable) { registered = it; prefs.registered = it }
        Note("Off by default. Only with a registered copy of VARA: the faster registered speed levels.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Audio latency  $latency ms", Modifier.weight(1f))
            TextButton({ latency = (latency - 50).coerceAtLeast(0) }, enabled = editable) { Text("−") }
            TextButton({ latency = (latency + 50).coerceAtMost(1000) }, enabled = editable) { Text("+") }
        }

        Section("Radio")
        Choice("Connection", Hookup.entries, hookup, { it.label }, editable) { hookup = it }
        if (hookup == Hookup.TRUSDX) {
            Text("Serial port  ${serialPorts.firstOrNull() ?: "none plugged in"}")
            Note(
                "The (tr)uSDX sends and receives its audio as data on its USB serial (CAT) port, so no sound card " +
                    "or microphone is used, and xara keys it over CAT. It needs the DL2MAN / PE1NNZ firmware with " +
                    "CAT streaming. Its speaker stays off while xara streams. xara tunes it over the same CAT stream " +
                    "(auto-tune and the Tune box). Experimental: not yet tested with a real (tr)uSDX.",
            )
            // It waits for the radio to confirm, so off the main thread
            if (running) TuneBox(tuneKhz, { tuneKhz = it }) { hz ->
                kotlin.concurrent.thread(name = "tune") { RigControl.tuneAny(hz)?.let { problem = it } }
            }
        } else {
            Choice("Audio in", inputs, inputs.find { it.id == capture }, { it?.label ?: "none" }, editable) { capture = it?.id ?: 0 }
            Choice("Audio out", outputs, outputs.find { it.id == playback }, { it?.label ?: "none" }, editable) { playback = it?.id ?: 0 }
            Choice("PTT", Ptt.entries, ptt, { it.label }, editable) { ptt = it }
            if (ptt == Ptt.HAMLIB) {
                OutlinedButton({ picking = true }, Modifier.fillMaxWidth(), enabled = editable) {
                    Text(if (rigLabel.isEmpty()) "Choose your radio…" else rigLabel)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        rigModel, { rigModel = it.filter(Char::isDigit) }, Modifier.weight(1f), enabled = editable,
                        label = { Text("Hamlib model") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    OutlinedTextField(
                        rigBaud, { rigBaud = it.filter(Char::isDigit) }, Modifier.weight(1f), enabled = editable,
                        label = { Text("Baud") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
                Toggle("Key PTT with the RTS line (Digirig)", pttRts, editable) { pttRts = it }
                Note(
                    "Pick your radio from Hamlib's list, or type its model number. With RTS on, PTT uses the " +
                        "interface's RTS line like a Digirig cable expects; off, PTT is a CAT command (some radios " +
                        "then transmit from the mic jack).",
                )
                Text(rigStatus, style = MaterialTheme.typography.bodySmall)
                if (rigConnected) TuneBox(tuneKhz, { tuneKhz = it }) { hz -> RigControl.tune(hz)?.let { problem = it } }
            }
            if (ptt != Ptt.VOX) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("PTT lead  $lead ms", Modifier.weight(1f))
                    TextButton({ lead = (lead - 50).coerceAtLeast(0) }, enabled = editable) { Text("−") }
                    TextButton({ lead = (lead + 50).coerceAtMost(1000) }, enabled = editable) { Text("+") }
                }
            }
            if (ptt == Ptt.RIGCTLD) {
                OutlinedTextField(
                    rigctld, { rigctld = it }, Modifier.fillMaxWidth(), enabled = editable, label = { Text("rigctld host:port") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                )
            }
            Toggle("Allow the phone's own speaker and mic", allowBuiltIn, editable) { allowBuiltIn = it }
            Note(
                "xara transmits into the audio output chosen above. Connect a USB audio interface such as a Digirig; " +
                    "with the toggle off, xara will not start on the phone's own speaker or mic. Key the radio with VOX " +
                    "or rigctld.",
            )
        }

        if (hookup == Hookup.TRUSDX || ptt != Ptt.VOX) {
            Section("Gateways (auto-tune)")
            OutlinedTextField(
                gateways, { gateways = it.uppercase() }, Modifier.fillMaxWidth(), enabled = editable,
                label = { Text("Gateway = dial kHz, comma separated") }, placeholder = { Text("W1AW=7100.5, K1ABC=7099.8") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            )
            Note(
                "When your Winlink client calls one of these, xara tunes the radio to its dial frequency first " +
                    "(over CAT). If the radio does not take the frequency, xara does not call. They also show as " +
                    "Tune buttons on xara's notification.",
            )
        }

        GatewaysOffline(prefs, canTune = hookup == Hookup.TRUSDX || ptt != Ptt.VOX, editable = editable) { entry ->
            // One frequency per gateway: a new pick replaces that gateway's old one
            val call = entry.substringBefore('=')
            gateways = (parseGateways(gateways).filter { it.first != call }.map { "${it.first}=${it.second}" } + entry)
                .joinToString(", ")
            prefs.gateways = gateways
        }

        Section("Receive")
        Toggle("Show other stations' traffic", monitor, editable && mode.isHF) { monitor = it }
        if (monitor && mode.isHF) {
            Choice("Show", listOf(false, true), monitorFrames, { if (it) "Every packet" else "Text only" }, editable) {
                monitorFrames = it
            }
            OutlinedTextField(
                monitorCalls, { monitorCalls = it.uppercase() }, Modifier.fillMaxWidth(), enabled = editable,
                label = { Text("Calls to name (optional)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            )
        }
        Note(
            if (mode.isHF) {
                "The Received tab always shows your own links. With this on it also decodes VARA HF traffic " +
                    "between other stations, like VARA's monitor. Answering stations show as #hash unless their " +
                    "call is listed. Every packet lists each frame heard."
            } else {
                "Showing other stations' traffic is for VARA HF; FM shows your own links only."
            },
        )

        Section("Troubleshooting")
        Toggle("Keep a debug log", debugLog, editable) { debugLog = it }
        Toggle("Record received audio", recordAudio, editable) { recordAudio = it }
        Note(
            "The debug log adds a timestamped line for every frame heard and sent, every host command and, " +
                "once a second, the receive and transmit levels, to debug.log in the app's storage. Recording " +
                "saves what the modem hears and sends (about 3 MB a minute) to recordings/. Both are read with " +
                "adb shell run-as io.github.x0rro.xara.",
        )

        Section("Clients")
        Toggle("Accept clients on the local network", lan, editable) { lan = it }
        Toggle("Web UI can control the radio", uiControl, editable) { uiControl = it }
        Note(
            if (lan) {
                val hosts = lanAddresses().ifEmpty { listOf("(no network address)") }
                "Point Winlink Express, Pat or another VARA client at ${hosts.joinToString { "$it:$COMMAND_PORT" }} " +
                    "(data ${COMMAND_PORT + 1}, KISS $KISS_PORT). Anyone on this network can use the modem."
            } else {
                "VARA command port $COMMAND_PORT, data ${COMMAND_PORT + 1}, KISS $KISS_PORT, on this phone only."
            },
        )
        Note("xara ${Native.version()}")
    }
}

@Composable
fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Toggle(label: String, on: Boolean, enabled: Boolean, set: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(on, set, enabled = enabled)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Choice(label: String, options: List<T>, chosen: T, name: (T) -> String, enabled: Boolean, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { if (enabled) open = it }) {
        OutlinedTextField(
            name(chosen), {}, Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
            readOnly = true, enabled = enabled, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { DropdownMenuItem({ Text(name(it)) }, { pick(it); open = false }) }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen() {
    val context = LocalContext.current
    val running by Modem.running.collectAsState()
    var reload by remember { mutableIntStateOf(0) }
    if (!running) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Start the modem to see its waterfall and status.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val prefs = remember { Prefs(context) }
    val url = "http://127.0.0.1:$UI_PORT/" + if (prefs.uiControl) "?token=${prefs.uiToken}" else ""
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                WebView(it).apply {
                    settings.javaScriptEnabled = true
                    // The UI server comes up a moment after Start; retry until it answers.
                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) view.postDelayed({ view.loadUrl(url) }, 1000)
                        }
                    }
                    loadUrl(url)
                }
            },
            update = { if (reload > 0) it.loadUrl(url) },
            modifier = Modifier.fillMaxSize(),
        )
        IconButton({ reload++ }, Modifier.align(Alignment.TopEnd)) { Icon(Icons.Default.Refresh, "Reload") }
    }
}

@Composable
fun ReceivedScreen() {
    val received by Modem.received.collectAsState()
    val scroll = rememberScrollState()
    LaunchedEffect(received.length) { scroll.animateScrollTo(scroll.maxValue) }
    Surface(Modifier.fillMaxSize()) {
        Text(
            received.ifEmpty { "Nothing received yet." },
            Modifier.verticalScroll(scroll).padding(12.dp),
            fontFamily = FontFamily.Monospace, fontSize = 13.sp,
            color = if (received.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun ReceivedActions() {
    val context = LocalContext.current
    val received by Modem.received.collectAsState()
    TextButton({
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, received)
        context.startActivity(Intent.createChooser(send, "Share received text"))
    }) { Text("Share") }
    TextButton({ Modem.clearReceived() }) { Text("Clear") }
}

@Composable
fun LogScreen() {
    val log by Modem.log.collectAsState()
    val state = rememberLazyListState()
    LaunchedEffect(log.size) { if (log.isNotEmpty()) state.scrollToItem(log.size - 1) }
    Surface(Modifier.fillMaxSize()) {
        LazyColumn(state = state, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
            items(log) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
        }
    }
}

@Composable
fun LogActions() {
    val context = LocalContext.current
    val log by Modem.log.collectAsState()
    TextButton({
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, log.joinToString("\n"))
        context.startActivity(Intent.createChooser(send, "Share log"))
    }) { Text("Share") }
    TextButton({ Modem.clearLog() }) { Text("Clear") }
}

/** A dial frequency field and a Tune button; [tune] gets the frequency in Hz. */
@Composable
private fun TuneBox(khz: String, onKhz: (String) -> Unit, tune: (Double) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            khz, { onKhz(it.filter { ch -> ch.isDigit() || ch == '.' }) }, Modifier.weight(1f),
            label = { Text("Dial frequency (kHz)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Button({ khz.toDoubleOrNull()?.times(1000)?.let(tune) }) { Text("Tune") }
    }
}

private val BANDS: List<Pair<String, ClosedFloatingPointRange<Double>?>> = listOf("Any band" to null) + GatewayList.BANDS

/**
 * The RMS gateway list kept on the phone: download it (openRMS Atlas) or import a Winlink-format
 * file while online, then pick gateways from it with no internet. [add] gets a `CALL=kHz` entry.
 */
@Composable
private fun GatewaysOffline(prefs: Prefs, canTune: Boolean, editable: Boolean, add: (String) -> Unit) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) } // bumped when a new list is saved
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var grid by remember { mutableStateOf(prefs.grid) }
    var band by remember { mutableStateOf(BANDS[3]) } // 40 m
    val channels = remember(version) { GatewayList.channels(context) }
    val at = remember(version) { GatewayList.savedAt(context) }
    val from = remember(version) { GatewayList.savedFrom(context) }

    fun saved(result: Result<Int>) {
        busy = false
        result.onSuccess {
            version++
            message = "Saved $it VARA HF channels."
            if (prefs.autoBand != GatewayList.AUTO_OFF) GatewayList.writeTuneFile(context, prefs.autoBand)
        }
            .onFailure { message = "Not updated: ${it.message}. The saved list is kept." }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        kotlin.concurrent.thread(name = "rms-import") {
            val r = runCatching {
                val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("could not open the file")
                val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "a file"
                GatewayList.import(context, input, name)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { saved(r) }
        }
    }

    Section("RMS gateways (offline list)")
    Text(
        if (at == 0L) "No list saved yet."
        else "List from ${java.text.DateFormat.getDateInstance().format(java.util.Date(at))} ($from) · ${channels.size} VARA HF channels",
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({
            busy = true; message = "Downloading…"
            kotlin.concurrent.thread(name = "rms-download") {
                val r = runCatching { GatewayList.download(context) }
                android.os.Handler(android.os.Looper.getMainLooper()).post { saved(r) }
            }
        }, enabled = !busy) { Text("Download") }
        OutlinedButton({ importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }, enabled = !busy) {
            Text("Import file")
        }
    }
    message?.let { Note(it) }
    OutlinedTextField(
        grid, { grid = it.uppercase().take(6); prefs.grid = grid }, Modifier.fillMaxWidth(),
        label = { Text("Your grid square") }, placeholder = { Text("FN42ab") }, singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
    )
    if (canTune && channels.isNotEmpty()) {
        var autoBand by remember { mutableStateOf(prefs.autoBand) }
        Choice("Auto-tune band", listOf(GatewayList.AUTO_OFF) + GatewayList.BANDS.map { it.first }, autoBand, { it }, true) {
            autoBand = it
            prefs.autoBand = it
            val n = GatewayList.writeTuneFile(context, it)
            message = if (it == GatewayList.AUTO_OFF) "Auto-tune only for the gateways listed above." else "Auto-tune on $it: $n gateways have a channel there."
            if (it != GatewayList.AUTO_OFF && Modem.running.value) {
                val band = it
                kotlin.concurrent.thread(name = "band") { message = GatewayList.retune(context, band) }
            }
        }
        Note(
            "With a band chosen, calling any gateway in the saved list tunes the radio to its channel on that band " +
                "first (your own list above still wins). A gateway with no channel on the band is not called. " +
                "Change band from xara's notification without leaving your Winlink client; it applies from the next call.",
        )
    }
    Choice("Band", BANDS, band, { it.first }, true) { band = it }
    val near = remember(channels, grid, band) {
        GatewayList.nearest(channels.filter { c -> band.second?.contains(c.dialKhz) ?: true }, grid, 12)
    }
    when {
        channels.isEmpty() -> {}
        GatewayList.gridCenter(grid) == null -> Note("Enter your grid square to see the nearest gateways.")
        near.isEmpty() -> Note("No gateways on this band in the saved list.")
        else -> near.forEach { (c, km) ->
            val stale = if (c.hoursSinceStatus > 24) " · last report ${c.hoursSinceStatus} h ago" else ""
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${c.call}  ${"%.1f".format(java.util.Locale.US, c.dialKhz)} kHz dial" + if (c.serviceCode == "XARA") "  · XARA" else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "VARA ${c.bandwidth} · ${km.toInt()} km · ${c.grid}" + (if (c.hours.isNotBlank()) " · hours ${c.hours}" else "") + stale,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (canTune) TextButton({ add(c.tuneEntry); message = "Added ${c.tuneEntry} to auto-tune." }, enabled = editable) { Text("Add") }
            }
        }
    }
    Note(
        "Download fetches Winlink's gateway list from openRMS Atlas (atlas.openrms.dev), only when you tap it. " +
            "Import file takes Pat's rmslist.json or any Winlink-format list. The list is kept on the phone, so this " +
            "works with no internet. Dial frequencies are Winlink's listed center minus 1.5 kHz (USB); set the " +
            "bandwidth shown in your Winlink client." + if (canTune) " Add puts a gateway in the auto-tune list." else "",
    )
}
