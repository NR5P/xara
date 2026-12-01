package io.github.x0rro.xara

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

enum class Mode(val label: String, val options: List<String>) {
    HF500("HF 500 Hz", listOf("--hf", "500")),
    HF2300("HF 2300 Hz", listOf("--hf", "2300")),
    HF2750("HF 2750 Hz", listOf("--hf", "2750")),
    FM_NARROW("FM narrow", listOf("--fm", "narrow")),
    FM_WIDE("FM wide", listOf("--fm", "wide"));

    val isHF: Boolean get() = this == HF500 || this == HF2300 || this == HF2750
}

enum class Ptt(val label: String) {
    VOX("VOX"),
    RIGCTLD("rigctld (network CAT)"),
    HAMLIB("Hamlib USB CAT (Digirig, QMX…)"),
}

/** The built-in rigctld that [RigControl] serves for [Ptt.HAMLIB]. */
const val RIG_ADDR = "127.0.0.1:4532"


/** How the radio is connected: its audio through a USB sound card, or a (tr)uSDX's audio over its CAT port. */
enum class Hookup(val label: String) {
    SOUND_CARD("USB sound card (Digirig or similar)"),
    TRUSDX("(tr)uSDX over USB, no sound card (experimental)"),
}

const val COMMAND_PORT = 8300
const val KISS_PORT = 8100
const val UI_PORT = 8080

/** What the app asks xara to run as; turned into the same options the `xara` command takes. */
data class ModemConfig(
    val call: String,
    val mode: Mode,
    val ptt: Ptt,
    val rigctld: String,
    val driveDb: Int,
    val lan: Boolean,
    val uiControl: Boolean,
    val uiToken: String,
    val capture: Int,
    val playback: Int,
    val stateDir: File,
    val monitor: Boolean = false,
    val monitorFrames: Boolean = false,
    val monitorCalls: List<String> = emptyList(),
    val audioLatencyMs: Int = 0,
    val pttLeadMs: Int = 0,
    /** Registered (full) VARA speeds: only for owners of a registered VARA license. */
    val registered: Boolean = false,
    /** Gateways to auto-tune for before calling: call to dial frequency in kHz. */
    val gateways: List<Pair<String, Double>> = emptyList(),
    /** Auto-tune for any gateway in the saved list, on the chosen band ([GatewayList.tuneFile]). */
    val gatewayFile: File? = null,
    /** A timestamped text log of the modem: frames, host commands, audio levels once a second. */
    val debugLog: File? = null,
    /** A FLAC recording of the audio heard and sent, with PTT, for troubleshooting. */
    val record: File? = null,
    val hookup: Hookup = Hookup.SOUND_CARD,
) {
    val callValid: Boolean
        get() = call.uppercase().matches(Regex("^[A-Z0-9]{3,7}(-[0-9]{1,2})?$")) && !call.uppercase().startsWith("N0CALL")

    fun arguments(): Array<String> {
        val bind = if (lan) "0.0.0.0" else "127.0.0.1"
        val a = mutableListOf("--call", call.uppercase())
        a += mode.options
        if (hookup == Hookup.TRUSDX) {
            // The radio's serial port, which TrusdxPort carries; PTT is TX0; and RX; in the same stream.
            a += listOf("--audio", "trusdx", "--capture", "app", "--playback", "app", "--radio", "--ptt", "trusdx")
        } else {
            a += listOf("--audio", "aaudio", "--capture", "$capture", "--playback", "$playback", "--radio")
            a += listOf("--ptt", when (ptt) {
                Ptt.VOX -> "vox"
                Ptt.RIGCTLD -> "rigctld:$rigctld"
                Ptt.HAMLIB -> "rigctld:$RIG_ADDR"
            })
            if (ptt != Ptt.VOX && pttLeadMs > 0) a += listOf("--ptt-lead-ms", "$pttLeadMs")
        }
        a += listOf("--drive-db", "$driveDb")
        if (audioLatencyMs > 0) a += listOf("--audio-latency-ms", "$audioLatencyMs")
        a += listOf("--addr", bind, "--port", "$COMMAND_PORT", "--kiss-port", "$KISS_PORT")
        a += listOf("--ui-port", "$UI_PORT", "--ui-addr", bind)
        if (uiControl) a += listOf("--ui-control", "--ui-token", uiToken)
        if (monitor && mode.isHF) {
            a += "--monitor"
            if (monitorFrames) a += "--monitor-frames"
            monitorCalls.forEach { a += listOf("--monitor-call", it) }
        }
        debugLog?.let { a += listOf("--debug-log", it.path) }
        record?.let { a += listOf("--record", it.path) }
        if (registered) a += "--registered" // the user owns a registered VARA license
        // Auto-tune through the rigctld that keys the radio, or a (tr)uSDX's own CAT stream
        if (hookup == Hookup.TRUSDX || ptt != Ptt.VOX) {
            gateways.forEach { (call, khz) -> a += listOf("--gateway", "$call=$khz") }
            gatewayFile?.let { a += listOf("--gateway-file", it.path) }
        }
        a += listOf("--state-dir", stateDir.path)
        return a.toTypedArray()
    }
}

/** Settings kept across launches. */
class Prefs(context: Context) {
    private val app: Context = context.applicationContext
    private val p = context.getSharedPreferences("xara", Context.MODE_PRIVATE)
    private val stateDir = File(context.filesDir, "xara")
    /** Troubleshooting files, in the app's own storage (`adb shell run-as io.github.x0rro.xara`). */
    val debugLogFile = File(context.filesDir, "debug.log")
    val recordingsDir = File(context.filesDir, "recordings")

    var call by string("call", "")
    var mode by string("mode", Mode.HF2300.name)
    var ptt by string("ptt", Ptt.VOX.name)
    var rigctld by string("rigctld", "192.168.1.10:4532")
    var driveDb by int("driveDb", -15) // -15 dB worked on air (FT-857D/Digirig, QMX)
    var audioLatencyMs by int("audioLatencyMs", 250) // phone USB audio + radio switching; 250 worked on air
    var rigModel by int("rigModel", 1022) // Hamlib model: 1022 Yaesu FT-857, 2057 QRP Labs QMX
    var rigBaud by int("rigBaud", 38400)
    var rigPttRts by bool("rigPttRts", true) // key on the adapter's RTS line (Digirig), else CAT
    var gateways by string("gateways", "") // "W1AW=7100.5, K1ABC=7099.8": auto-tune before calling
    var registered by bool("registered", false) // full speed: off until the user says they own a VARA license
    var pttLeadMs by int("pttLeadMs", 250) // radio's TX switching time; 250 measured on an FT-857D
    var lan by bool("lan", false)
    var uiControl by bool("uiControl", false)
    var allowBuiltIn by bool("allowBuiltIn", false)
    var capture by int("capture", 0)
    var playback by int("playback", 0)
    var monitor by bool("monitor", false)
    var monitorFrames by bool("monitorFrames", false)
    var monitorCalls by string("monitorCalls", "")
    var grid by string("grid", "") // the station's locator, for the nearest gateways in the offline list
    var lastGateway by string("lastGateway", "") // the gateway auto-tune last tuned for (or refused), from xara's log
    var autoBand by string("autoBand", "40 m") // auto-tune any listed gateway on this band; "Off" for only the list above
    var debugLog by bool("debugLog", false)
    var recordAudio by bool("recordAudio", false)
    var hookup by string("hookup", Hookup.SOUND_CARD.name)

    /** A token kept across launches, so a bookmarked controlling web UI keeps working. */
    val uiToken: String
        get() = p.getString("uiToken", null) ?: run {
            val chars = ('A'..'Z') + ('a'..'z') + ('0'..'9')
            val r = SecureRandom()
            String(CharArray(32) { chars[r.nextInt(chars.size)] }).also { p.edit().putString("uiToken", it).apply() }
        }

    fun config() = ModemConfig(
        call, Mode.valueOf(mode), Ptt.valueOf(ptt), rigctld, driveDb, lan, uiControl, uiToken,
        capture, playback, stateDir, monitor, monitorFrames,
        monitorCalls.uppercase().split(' ', ',').filter { it.isNotBlank() },
        audioLatencyMs,
        pttLeadMs,
        registered,
        // With an auto-tune band, your own entries count only on that band (another band's would win over it)
        parseGateways(gateways).filter { (_, khz) ->
            GatewayList.BANDS.firstOrNull { it.first == autoBand }?.second?.contains(khz) ?: true
        },
        debugLog = debugLogFile.takeIf { debugLog },
        record = if (recordAudio) {
            recordingsDir.mkdirs()
            File(recordingsDir, "xara-${java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())}.flac")
        } else {
            null
        },
        hookup = Hookup.valueOf(hookup),
        gatewayFile = if (autoBand == GatewayList.AUTO_OFF) {
            null
        } else {
            GatewayList.writeTuneFile(app, autoBand) // fresh for this start: the list may be newer
            GatewayList.tuneFile(app).takeIf { it.exists() }
        },
    )

    private fun string(k: String, d: String) = object : kotlin.properties.ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = p.getString(k, d) ?: d
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String) =
            p.edit().putString(k, value).apply()
    }

    private fun int(k: String, d: Int) = object : kotlin.properties.ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = p.getInt(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Int) =
            p.edit().putInt(k, value).apply()
    }

    private fun bool(k: String, d: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = p.getBoolean(k, d)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) =
            p.edit().putBoolean(k, value).apply()
    }
}

/** An audio device as the app offers it; xara opens it by id. */
data class Device(val id: Int, val label: String, val builtIn: Boolean, val usb: Boolean, val speaker: Boolean = false)

object AudioDevices {
    private val builtInTypes = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_TELEPHONY,
    )
    private val usbTypes = setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    )

    fun list(context: Context, inputs: Boolean): List<Device> {
        val am = context.getSystemService(AudioManager::class.java)
        val flag = if (inputs) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS
        return am.getDevices(flag).map {
            // Built-in devices all carry the phone's model as their product name, so name them
            // by what they are: the earpiece is far too quiet to be heard by another device.
            val label = when (it.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone mic" + (it.address.takeIf { a -> a.isNotEmpty() }?.let { a -> " ($a)" } ?: "")
                AudioDeviceInfo.TYPE_TELEPHONY -> "Phone call audio"
                in usbTypes -> "${it.productName} (USB)"
                else -> "${it.productName} (type ${it.type})"
            }
            Device(it.id, label, it.type in builtInTypes, it.type in usbTypes, it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        }
    }
}

/** This device's IPv4 addresses, for clients on the LAN. */
fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .map { it.hostAddress ?: "" }
        .filter { it.isNotEmpty() }
}.getOrDefault(emptyList())

/** "W1AW=7100.5, K1ABC 7099.8" (commas, semicolons or lines) to (call, kHz) pairs; bad entries skipped. */
fun parseGateways(s: String): List<Pair<String, Double>> =
    s.split(',', ';', '\n').mapNotNull { e ->
        val p = e.trim().split('=', ' ', limit = 2).map { it.trim() }
        val khz = p.getOrNull(1)?.toDoubleOrNull()
        if (p[0].isEmpty() || khz == null || khz !in 100.0..1_000_000.0) null else p[0].uppercase() to khz
    }
