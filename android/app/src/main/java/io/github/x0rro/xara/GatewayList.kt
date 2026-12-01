package io.github.x0rro.xara

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One VARA HF channel of an RMS gateway, from a Winlink-format gateway list. */
data class GatewayChannel(
    val call: String,
    /** The dial frequency to set on the radio (USB): Winlink lists the channel's center, 1.5 kHz above. */
    val dialKhz: Double,
    /** VARA HF bandwidth to set in the Winlink client: 500, 2300 or 2750 Hz. */
    val bandwidth: Int,
    val grid: String,
    val lat: Double,
    val lon: Double,
    val hours: String,
    /** Hours since the gateway last reported to Winlink. */
    val hoursSinceStatus: Int,
    /** PUBLIC, or XARA for a gateway running xara. */
    val serviceCode: String = "PUBLIC",
) {
    /** The entry for the auto-tune list, `CALL=kHz`. */
    val tuneEntry: String get() = "$call=${"%.1f".format(java.util.Locale.US, dialKhz)}"
}

/**
 * The RMS gateway list kept on the phone, so choosing a gateway and auto-tune work with no internet.
 * It is downloaded on request from openRMS Atlas, or imported from a file (Pat's `rmslist.json`, or
 * anything in Winlink's gateway-status format). A failed download or import keeps the saved copy.
 */
object GatewayList {
    /** Bands to choose channels from, with their dial ranges in kHz. */
    val BANDS = listOf(
        "80 m" to 3500.0..4000.0, "60 m" to 5250.0..5450.0, "40 m" to 7000.0..7300.0, "30 m" to 10100.0..10150.0,
        "20 m" to 14000.0..14350.0, "17 m" to 18068.0..18168.0, "15 m" to 21000.0..21450.0,
    )
    /** The bands offered on xara's notification, for changing band from inside the Winlink client. */
    val QUICK_BANDS = listOf("80 m", "40 m", "20 m")
    const val AUTO_OFF = "Off"

    /**
     * Tunes the radio now for [band]: to the channel there of the gateway auto-tune last worked for,
     * or else of the nearest gateway in the saved list. Blocks for the radio; returns what happened.
     */
    fun retune(context: Context, band: String): String {
        val range = BANDS.firstOrNull { it.first == band }?.second ?: return "Auto-tune is off."
        val prefs = Prefs(context)
        val onBand = channels(context).filter { it.dialKhz in range }
        val last = Modem.lastGateway.ifEmpty { prefs.lastGateway }
        val base = last.substringBefore('-')
        val target = if (last.isNotEmpty()) {
            parseGateways(prefs.gateways).firstOrNull { (c, khz) -> (c == last || c == base) && khz in range }
                ?.let { (c, khz) -> c to khz }
                ?: onBand.firstOrNull { it.call == last || it.call == base || it.call.substringBefore('-') == base }
                    ?.let { it.call to it.dialKhz }
                ?: return "Auto-tune on $band. $last has no $band channel in the gateway list; radio not moved."
        } else {
            nearest(onBand, prefs.grid, 1).firstOrNull()?.let { (c, _) -> c.call to c.dialKhz }
                ?: return "Auto-tune on $band. No gateway to tune for yet; the radio tunes when your client calls."
        }
        val (call, khz) = target
        val err = RigControl.tuneAny(khz * 1000)
        val f = "%.1f".format(java.util.Locale.US, khz)
        return if (err == null) "Tuned to $f kHz for $call ($band)." else "Auto-tune on $band, but not tuned: $err"
    }

    /** The file the modem reads at every call (`--gateway-file`): one channel per gateway on the chosen band. */
    fun tuneFile(context: Context) = File(context.filesDir, "autotune.txt")

    /**
     * Writes [tuneFile] for [band]: each gateway in the saved list with its first channel on that band,
     * or `CALL=` when it has none there (the modem then refuses to call it rather than call on the wrong
     * band). Returns how many gateways have a channel on the band.
     */
    fun writeTuneFile(context: Context, band: String): Int {
        val range = BANDS.firstOrNull { it.first == band }?.second
        val f = tuneFile(context)
        if (range == null) {
            f.delete()
            return 0
        }
        val byCall = LinkedHashMap<String, GatewayChannel?>()
        for (c in channels(context)) {
            val have = byCall[c.call]
            if (have == null && c.dialKhz in range) byCall[c.call] = c else if (!byCall.containsKey(c.call)) byCall[c.call] = null
        }
        val text = buildString {
            append("# xara auto-tune from the saved gateway list\n# band $band\n")
            byCall.forEach { (call, c) -> append(call).append('=').append(c?.let { "%.1f".format(java.util.Locale.US, it.dialKhz) } ?: "").append('\n') }
        }
        val tmp = File(f.path + ".new")
        tmp.writeText(text)
        tmp.renameTo(f)
        return byCall.values.count { it != null }
    }

    /**
     * openRMS Atlas: Winlink's gateway list in Winlink's own format, no key needed. PUBLIC gateways,
     * and XARA ones (VARA-compatible gateways running xara, which openRMS lists under their own code).
     */
    const val SOURCE_URL = "https://atlas.openrms.dev/gateway/status.json?ServiceCodes=PUBLIC%20XARA"
    private const val FILE = "rmslist.json"
    private const val MAX_BYTES = 20 shl 20

    private var cache: Pair<Long, List<GatewayChannel>>? = null

    /** Modems that are not VARA HF, which a feed might still list as "VARA". */
    private val OTHER_MODEMS = listOf("MERCURY", "DATA2G", "MODEM73", "ION", "FREEDATA", "ARDOP", "PACTOR", "PACKET")
    /** Service codes a VARA HF client can call: PUBLIC, and XARA (VARA-compatible gateways running xara). */
    private val CODES = setOf("PUBLIC", "XARA")

    private fun file(context: Context) = File(context.filesDir, FILE)
    private fun prefs(context: Context) = context.getSharedPreferences("xara", Context.MODE_PRIVATE)

    /** When the saved list was fetched or imported (ms), or 0 when there is none. */
    fun savedAt(context: Context): Long = if (file(context).exists()) prefs(context).getLong("rmsListAt", 0) else 0
    fun savedFrom(context: Context): String = prefs(context).getString("rmsListFrom", "") ?: ""

    /** The saved list's VARA HF channels; empty when there is none. */
    fun channels(context: Context): List<GatewayChannel> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        cache?.let { (at, list) -> if (at == f.lastModified()) return list }
        val list = runCatching { parse(f.readText()) }.getOrDefault(emptyList())
        cache = f.lastModified() to list
        return list
    }

    /** Downloads the list from openRMS Atlas and saves it; returns the number of channels, or throws. */
    fun download(context: Context): Int {
        val c = URL(SOURCE_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "xara-android")
        c.setRequestProperty("Accept", "application/json")
        try {
            if (c.responseCode != 200) throw IllegalStateException("the server answered ${c.responseCode}")
            return save(context, c.inputStream, "openRMS Atlas")
        } finally {
            c.disconnect()
        }
    }

    /** Imports a Winlink-format list from a file the user picked; returns the number of channels, or throws. */
    fun import(context: Context, input: InputStream, name: String): Int = save(context, input, name)

    private fun save(context: Context, input: InputStream, from: String): Int {
        val text = input.use { s ->
            val b = s.readBytes()
            if (b.size > MAX_BYTES) throw IllegalArgumentException("the file is too large for a gateway list")
            String(b, Charsets.UTF_8)
        }
        val list = try {
            parse(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("not a Winlink gateway list (${e.message})")
        }
        if (list.isEmpty()) throw IllegalArgumentException("the list has no VARA HF gateways")
        // Write beside the old copy, then swap, so a failure never leaves the phone without a list
        val f = file(context)
        val tmp = File(f.path + ".new")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) throw IllegalStateException("could not save the list")
        prefs(context).edit().putLong("rmsListAt", System.currentTimeMillis()).putString("rmsListFrom", from).apply()
        cache = f.lastModified() to list
        return list.size
    }

    /** VARA HF channels in Winlink's gateway-status JSON (`{"Gateways": [...]}`). */
    fun parse(text: String): List<GatewayChannel> {
        val gateways = JSONObject(text).getJSONArray("Gateways")
        val out = ArrayList<GatewayChannel>()
        for (i in 0 until gateways.length()) {
            val g = gateways.getJSONObject(i)
            val call = g.optString("Callsign").uppercase()
            val channels = g.optJSONArray("GatewayChannels") ?: continue
            for (j in 0 until channels.length()) {
                val ch = channels.getJSONObject(j)
                val modes = ch.optString("SupportedModes").uppercase()
                val hz = ch.optLong("Frequency")
                if (!modes.startsWith("VARA") || "FM" in modes || hz <= 0 || hz >= 30_000_000) continue
                // PUBLIC and XARA only: openRMS lists Mercury and Data2G gateways as "VARA" under their own codes
                val code = ch.optString("ServiceCode", "PUBLIC").uppercase()
                if (code !in CODES) continue
                // And never another modem, however a feed labels it
                if (OTHER_MODEMS.any { it in modes || it in code }) continue
                val bw = when {
                    "2750" in modes -> 2750
                    "500" in modes -> 500
                    else -> 2300
                }
                val grid = ch.optString("Gridsquare").ifEmpty { g.optString("Gridsquare") }
                val (lat, lon) = gridCenter(grid) ?: (g.optDouble("Latitude", Double.NaN) to g.optDouble("Longitude", Double.NaN))
                out += GatewayChannel(
                    call, (hz - 1500) / 1000.0, bw, grid.uppercase(), lat, lon,
                    ch.optString("OperatingHours"), g.optInt("HoursSinceStatus", 0), code,
                )
            }
        }
        return out
    }

    /** The channels nearest to [grid], closest first, with their distance in km. */
    fun nearest(list: List<GatewayChannel>, grid: String, n: Int, maxKhz: Double? = null): List<Pair<GatewayChannel, Double>> {
        val (lat, lon) = gridCenter(grid) ?: return emptyList()
        return list.asSequence()
            .filter { maxKhz == null || it.dialKhz < maxKhz }
            .filter { !it.lat.isNaN() && !it.lon.isNaN() }
            .map { it to km(lat, lon, it.lat, it.lon) }
            .sortedBy { it.second }
            .take(n)
            .toList()
    }

    /** The center of a 4- or 6-character Maidenhead locator, or null. */
    fun gridCenter(grid: String): Pair<Double, Double>? {
        val g = grid.trim().uppercase()
        if (g.length < 4 || !g[0].isLetter() || !g[1].isLetter() || !g[2].isDigit() || !g[3].isDigit()) return null
        if (g[0] !in 'A'..'R' || g[1] !in 'A'..'R') return null
        var lon = (g[0] - 'A') * 20.0 + (g[2] - '0') * 2.0 - 180
        var lat = (g[1] - 'A') * 10.0 + (g[3] - '0') * 1.0 - 90
        if (g.length >= 6 && g[4] in 'A'..'X' && g[5] in 'A'..'X') {
            lon += (g[4] - 'A') * (2.0 / 24) + 1.0 / 24
            lat += (g[5] - 'A') * (1.0 / 24) + 0.5 / 24
        } else {
            lon += 1.0
            lat += 0.5
        }
        return lat to lon
    }

    private fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = Math.toRadians(1.0)
        val a = sin((lat2 - lat1) * r / 2).pow(2) + cos(lat1 * r) * cos(lat2 * r) * sin((lon2 - lon1) * r / 2).pow(2)
        return 2 * 6371 * asin(sqrt(a))
    }
}
