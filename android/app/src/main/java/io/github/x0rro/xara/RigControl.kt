package io.github.x0rro.xara

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Rig control over a USB serial adapter (Digirig, FTDI, CH34x, or a radio's own USB CAT such as the QMX),
 * through Hamlib, served to the modem as a minimal rigctld on 127.0.0.1:4532. The modem keys PTT with its
 * existing `--ptt rigctld:127.0.0.1:4532`, so no modem code changes; other apps on the phone that speak
 * rigctld (for example to set the frequency) can use the same port.
 *
 * Hamlib is not thread safe, so every rig call goes through [lock]. PTT is released whenever a client
 * disconnects while keyed, the adapter is unplugged, or rig control stops.
 */
object RigControl {
    /** Hamlib's RIG_MODE_USB. */
    private const val RIG_MODE_USB = 1L shl 2

    const val PORT = 4532
    private const val ACTION_PERMISSION = "io.github.x0rro.xara.USB_PERMISSION"

    val status = MutableStateFlow("Radio not connected")
    val connected = MutableStateFlow(false)

    private val lock = Any()
    private var rig: HamlibRig? = null
    private var device: UsbDevice? = null
    private var server: ServerSocket? = null
    @Volatile private var keyed = false
    /** PTT on the adapter's RTS line (Digirig) instead of a CAT command; Hamlib keeps the port for CAT. */
    @Volatile private var rts = true
    private var receiver: BroadcastReceiver? = null
    private val main = Handler(Looper.getMainLooper())

    /** USB serial adapters Hamlib could use, as offered by usb-serial-for-android. */
    fun adapters(context: Context): List<UsbDevice> {
        val um = context.getSystemService(UsbManager::class.java)
        return UsbSerialProber.getDefaultProber().findAllDrivers(um).map { it.device }
    }

    /**
     * Opens the radio (asking for USB permission first if needed) and starts the rigctld server.
     * [done] runs on the main thread with null on success or a message for the user.
     */
    fun connect(context: Context, model: Int, baud: Int, pttRts: Boolean, done: (String?) -> Unit) {
        val app = context.applicationContext
        if (connected.value) return done(null)
        val um = app.getSystemService(UsbManager::class.java)
        RigUsbSerial.setUsbManager(um)
        val dev = adapters(app).firstOrNull() ?: return done("No USB serial adapter found. Is the Digirig plugged in?")
        listen(app)
        if (um.hasPermission(dev)) {
            open(dev, model, baud, pttRts, done)
            return
        }
        status.value = "Waiting for USB permission…"
        pending = Triple(dev, model, baud) to done
        pendingRts = pttRts
        val intent = Intent(ACTION_PERMISSION).setPackage(app.packageName)
        um.requestPermission(dev, PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_MUTABLE))
    }

    private var pending: Pair<Triple<UsbDevice, Int, Int>, (String?) -> Unit>? = null
    private var pendingRts = true

    private fun listen(app: Context) {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val d: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                when (intent.action) {
                    ACTION_PERMISSION -> {
                        val p = pending ?: return
                        pending = null
                        val (dev, model, baud) = p.first
                        if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(dev, model, baud, pendingRts, p.second)
                        else { status.value = "USB permission denied"; p.second("USB permission was denied.") }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> if (d != null && d.deviceId == device?.deviceId) {
                        RigUsbSerial.markGone()
                        disconnect()
                        status.value = "Radio adapter unplugged"
                    }
                }
            }
        }
        val f = IntentFilter().apply { addAction(ACTION_PERMISSION); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(app, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = r
    }

    private fun open(dev: UsbDevice, model: Int, baud: Int, pttRts: Boolean, done: (String?) -> Unit) {
        status.value = "Connecting to the radio…"
        thread(name = "rig-open") {
            val error = try {
                if (!HamlibRig.load()) throw RigException("Hamlib could not load: ${HamlibRig.loadError()}")
                val r = HamlibRig()
                synchronized(lock) { r.open(model, baud, "android-usb:${dev.deviceId}:0", false); rts = pttRts }
                val hz = synchronized(lock) { runCatching { r.frequency }.getOrNull() }
                // The QMX in Digi mode sends a single resynthesized tone, which suits FT8/JS8 and
                // ruins VARA's many carriers: put it in USB. Other radios keep the mode they are in.
                val usb = if (model == RadioPreset.QMX_MODEL) {
                    synchronized(lock) { runCatching { r.setMode(RIG_MODE_USB, 0) } }.fold({ " · USB mode" }, { " · could not set USB mode" })
                } else ""
                synchronized(lock) { rig = r; device = dev; keyed = false }
                startServer()
                connected.value = true
                status.value = "Radio connected" + (hz?.let { " · %.3f kHz".format(it / 1000) } ?: "") + usb + if (pttRts) " · PTT on RTS" else " · PTT on CAT"
                null
            } catch (e: Exception) {
                status.value = "Radio not connected: ${e.message}"
                e.message ?: "Could not open the radio."
            }
            main.post { done(error) }
        }
    }

    /** Releases PTT, stops the server and closes the radio. */
    fun disconnect() {
        server?.runCatching { close() }
        server = null
        synchronized(lock) {
            rig?.let { r ->
                if (keyed) runCatching { key(r, false) }
                keyed = false
                r.close()
            }
            rig = null
            device = null
        }
        RigUsbSerial.close()
        if (connected.value) status.value = "Radio disconnected"
        connected.value = false
    }

    /** Keys or unkeys the radio, on RTS or over CAT; call with [lock] held. */
    private fun key(r: HamlibRig, on: Boolean) {
        if (rts) {
            if (RigUsbSerial.setRts(if (on) 1 else 0) != 0) throw RigException("could not set RTS on the USB adapter")
        } else r.setPtt(on)
    }

    /** Frequency in Hz, or null if the radio did not answer. */
    fun frequency(): Double? = synchronized(lock) { rig?.runCatching { frequency }?.getOrNull() }

    /** Sets the dial frequency; null on success, else the error. */
    /** Tunes whichever radio xara controls: a (tr)uSDX the modem has open, else the Hamlib radio. */
    fun tuneAny(hz: Double): String? = when (Native.trusdxTune(hz.toLong())) {
        0 -> null
        2 -> "the (tr)uSDX did not confirm the frequency"
        3 -> "the (tr)uSDX reports another frequency"
        else -> tune(hz)
    }

    fun tune(hz: Double): String? = synchronized(lock) {
        val r = rig ?: return "Radio not connected"
        runCatching { r.setFrequency(hz) }.exceptionOrNull()?.message
    }

    private fun startServer() {
        // IPv4 explicitly: the modem dials 127.0.0.1, and Android's getLoopbackAddress() may be ::1
        val s = ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }
        server = s
        thread(name = "rigctld", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(name = "rigctld-client", isDaemon = true) { serve(c) }
            }
        }
    }

    private fun serve(c: Socket) {
        var keyedHere = false
        c.use { sock ->
            val input = BufferedReader(InputStreamReader(sock.getInputStream()))
            val out = sock.getOutputStream()
            while (true) {
                val line = runCatching { input.readLine() }.getOrNull() ?: break
                val reply = handle(line.trim()) { on -> keyedHere = on } ?: break
                runCatching { out.write(reply.toByteArray()); out.flush() }.onFailure { return@use }
            }
        }
        // A modem that drops the connection mid-transmission must not leave the radio keyed
        if (keyedHere) synchronized(lock) { rig?.let { r -> runCatching { key(r, false) } }; keyed = false }
    }

    /** One rigctld command; returns the reply, or null to close the connection. */
    private fun handle(cmd: String, onPtt: (Boolean) -> Unit): String? {
        val parts = cmd.split(Regex("\\s+"))
        val rprt = { e: Throwable? -> if (e == null) "RPRT 0\n" else "RPRT -1\n" }
        return when (parts[0]) {
            "T", "\\set_ptt" -> {
                val on = parts.getOrNull(1)?.let { it != "0" } ?: return "RPRT -1\n"
                val e = synchronized(lock) {
                    val r = rig ?: return "RPRT -1\n"
                    runCatching { key(r, on) }.exceptionOrNull().also { if (it == null) keyed = on }
                }
                if (e == null) onPtt(on)
                rprt(e)
            }
            "t", "\\get_ptt" -> "${if (keyed) 1 else 0}\n"
            "f", "\\get_freq" -> frequency()?.let { "${it.toLong()}\n" } ?: "RPRT -1\n"
            "F", "\\set_freq" -> {
                val hz = parts.getOrNull(1)?.toDoubleOrNull() ?: return "RPRT -1\n"
                if (tune(hz) == null) "RPRT 0\n" else "RPRT -1\n"
            }
            "q", "Q", "\\quit" -> null
            "" -> ""
            else -> "RPRT -11\n" // not implemented
        }
    }
}
