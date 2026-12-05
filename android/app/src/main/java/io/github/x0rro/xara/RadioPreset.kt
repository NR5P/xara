package io.github.x0rro.xara

import android.content.Context
import android.hardware.usb.UsbDevice

/**
 * Settings for the radio interface that is plugged in, used by the Winlink launcher and by Start:
 * a QMX gets its Hamlib model, CAT PTT and its own audio; any other USB serial interface is taken
 * as a Digirig-style one (RTS PTT, the saved radio, its audio). Call sign, drive and the full-speed
 * switch are left alone.
 */
object RadioPreset {
    /** True if [dev] is a QRP Labs QMX. */
    fun isQmx(dev: UsbDevice?) = dev?.productName.orEmpty().contains("QMX", ignoreCase = true)

    /**
     * Applies the preset to [prefs]. False if the interface's USB audio input and output are not both
     * present yet (right after plug-in); no stale audio device ids are kept.
     */
    fun apply(context: Context, prefs: Prefs, dev: UsbDevice): Boolean {
        val qmx = isQmx(dev)
        prefs.ptt = Ptt.HAMLIB.name
        if (qmx) {
            prefs.rigModel = QMX_MODEL // its own USB audio, PTT as a CAT command
            prefs.rigPttRts = false
        } else {
            if (prefs.rigModel == QMX_MODEL) prefs.rigModel = 1022 // a Digirig: back to a Digirig radio
            prefs.rigPttRts = true // a Digirig keys the DATA-port PTT on RTS
        }
        val ins = AudioDevices.list(context, true).filter { it.usb }
        val outs = AudioDevices.list(context, false).filter { it.usb }
        val match = { d: Device -> d.label.contains("QMX", true) == qmx }
        val i = ins.firstOrNull(match) ?: return false
        val o = outs.firstOrNull(match) ?: return false
        prefs.capture = i.id
        prefs.playback = o.id
        if (prefs.audioLatencyMs == 0) prefs.audioLatencyMs = 250
        return true
    }

    const val QMX_MODEL = 2057
}
