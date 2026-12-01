package io.github.x0rro.xara

/** The Rust modem (crates/xara-ffi), which runs exactly as the `xara` command does. */
object Native {
    init {
        System.loadLibrary("xara_ffi")
    }

    external fun version(): String

    /** Starts xara with command-line options; returns a handle, or 0 if one is already running. */
    external fun start(args: Array<String>): Long

    /** False once the modem has stopped by itself (bad options, audio failure). */
    external fun running(handle: Long): Boolean

    /** Stops the modem, releasing PTT first, and frees the handle. Returns the exit status. */
    external fun stop(handle: Long): Int

    /** Tune carrier on/off (at most 20 s, as the web UI's Tune); false when not running.
     *  TODO(app): a TUNE button in the Modem screen, as the Linux and Windows apps have. */
    external fun tune(on: Boolean): Boolean

    /** TX drive in dB (-30..0) while running, e.g. while tuning for ALC; false when not running. */
    external fun setDrive(db: Double): Boolean

    /** The next line xara logged, or null. */
    external fun nextLog(): String?

    /** The next piece of what the modem received, as readable text, or null. */
    external fun nextReceived(): String?

    /** Bytes read from a (tr)uSDX's serial port: the first [n] of [data]. */
    external fun serialIn(data: ByteArray, n: Int)

    /** Fills [buf] with bytes to write to the radio, waiting up to [waitMs] for some; returns how many. */
    external fun serialOut(buf: ByteArray, waitMs: Int): Int

    /** The serial port is gone; the modem stops, saying [why]. */
    external fun serialFailed(why: String)

    /** Tunes a running (tr)uSDX to [hz]: 0 tuned, 1 none open, 2 not confirmed, 3 another frequency. */
    external fun trusdxTune(hz: Long): Int
}
