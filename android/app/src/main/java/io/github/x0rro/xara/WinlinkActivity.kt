package io.github.x0rro.xara

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * One tap (or plugging in the radio): find the radio interface, start the modem with rig control and
 * the settings that worked on air, wait for the VARA ports, then open the Winlink client (WoAD).
 * Anything it cannot work out (no call sign yet, no microphone permission, no interface) opens the
 * full settings screen instead.
 */
class WinlinkActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        when {
            Modem.running.value -> return openClient()
            !prefs.config().callValid -> return settings("Set your call sign first.")
            prefs.config().hookup == Hookup.TRUSDX -> return startTrusdx(prefs) // no microphone needed
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                return settings("Allow microphone access, then press Start once.")
        }
        val adapter = RigControl.adapters(this).firstOrNull()
            ?: return settings("No radio interface found. Plug in the Digirig or the radio's USB cable.")
        say("Starting the modem…")
        // On plug-in, Android reports the USB device before its sound card is ready: wait for it
        thread(name = "wait-audio") {
            val ok = (1..20).any { RadioPreset.apply(this, prefs, adapter) || run { Thread.sleep(250); false } }
            main.post { if (ok) start(prefs) else settings("The radio's USB audio did not appear. Replug it and try again.") }
        }
    }

    private fun start(prefs: Prefs) {
        RigControl.connect(this, prefs.rigModel, prefs.rigBaud, prefs.rigPttRts) { err ->
            if (err != null) return@connect settings(err)
            startModem(prefs)
        }
    }

    /** (tr)uSDX (experimental): audio and PTT go over its own USB serial port, no Hamlib or sound card. */
    private fun startTrusdx(prefs: Prefs) {
        val driver = TrusdxPort.drivers(this).firstOrNull()
            ?: return settings("No (tr)uSDX found. Plug in its USB cable.")
        say("Starting the modem for the (tr)uSDX…")
        TrusdxPort.requestPermission(this, driver.device) { granted ->
            if (granted) startModem(prefs) else settings("USB access to the (tr)uSDX was not given.")
        }
    }

    private fun startModem(prefs: Prefs) {
        Modem.start(this, prefs.config())
        thread(name = "wait-ports") {
            val up = (1..40).any { Thread.sleep(250); portOpen(COMMAND_PORT) && portOpen(COMMAND_PORT + 1) }
            main.post { if (up) openClient() else settings("The modem did not start; see its Log.") }
        }
    }

    private fun openClient() {
        val woad = packageManager.getLaunchIntentForPackage(WOAD)
        if (woad == null) settings("Modem running. Install WoAD to send Winlink mail.")
        else { startActivity(woad); finish() }
    }

    private fun settings(why: String) {
        say(why)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun portOpen(port: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) }
    }.isSuccess

    companion object {
        const val WOAD = "com.sumusltd.woad"
    }
}
