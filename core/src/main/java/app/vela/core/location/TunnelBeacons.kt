package app.vela.core.location

/**
 * The Bluetooth beacons that cities put in road tunnels (the Waze Beacons program, whose FAQ calls the
 * technology "open and free to use by other navigation services"). Each one sends an Eddystone UID
 * frame: one byte of frame type, one of power, ten of namespace, the same for all of them, and six of
 * its own number. The frame does not say where the beacon is, so today NavSTR only counts them.
 */
object TunnelBeacons {
    /** The Bluetooth service that Eddystone frames travel under. */
    const val SERVICE = "0000feaa-0000-1000-8000-00805f9b34fb"

    private const val UID_FRAME: Byte = 0x00
    private const val HEAD = 2
    private const val INSTANCE = 6
    private val NAMESPACE = intArrayOf(0xED, 0xE5, 0xA7, 0xB1, 0x98, 0x6E, 0x2B, 0xE4, 0xCA, 0x5A).map { it.toByte() }.toByteArray()

    /** What the phone's Bluetooth chip compares a frame with, and the bits it looks at: any power, any beacon. */
    val FILTER: ByteArray = byteArrayOf(UID_FRAME, 0) + NAMESPACE
    val MASK: ByteArray = byteArrayOf(-1, 0) + ByteArray(NAMESPACE.size) { -1 }

    /** The beacon's own number, or null for a frame that is not a tunnel beacon's. */
    fun instance(frame: ByteArray?): String? {
        if (frame == null || frame.size < FILTER.size + INSTANCE || frame[0] != UID_FRAME) return null
        if (NAMESPACE.indices.any { frame[HEAD + it] != NAMESPACE[it] }) return null
        return frame.copyOfRange(FILTER.size, FILTER.size + INSTANCE).joinToString("") { "%02x".format(it) }
    }
}

/** What one drive heard. The beacons' numbers stay in memory, only to count each beacon once: a number
 *  stands for a place, so it is never written down. */
class BeaconTally {
    private val ids = HashSet<String>()
    private var lastMs = 0L
    private var strongest: Int? = null
    private var tunnels = 0

    /** Notes a frame. True when it begins a new tunnel: no beacon for [NEW_TUNNEL_MS] before it. */
    fun add(id: String, rssi: Int, atMs: Long): Boolean {
        val begins = tunnels == 0 || atMs - lastMs > NEW_TUNNEL_MS
        if (begins) tunnels++
        lastMs = atMs
        ids += id
        strongest = maxOf(strongest ?: rssi, rssi)
        return begins
    }

    /** [others] = other Bluetooth devices heard when the drive began, null when that was not measured. */
    fun result(others: Int?, error: Int): Result = Result(ids.size, tunnels, strongest, others, error)

    /** [error] is Android's scan error, 0 for none. */
    data class Result(val beacons: Int, val tunnels: Int, val strongest: Int?, val others: Int?, val error: Int) {
        /** No beacon means something only when the scan heard anything at all. */
        val proven: Boolean get() = error == 0 && (beacons > 0 || (others ?: 0) > 0)

        fun line(): String = "beacons=$beacons tunnels=$tunnels strongest=${strongest ?: "-"} others=${others ?: "-"} error=$error"
    }

    companion object {
        const val NEW_TUNNEL_MS = 60_000L

        /** [Result.line] read back, null for anything else. */
        fun parse(line: String): Result? {
            val v = line.split(' ').mapNotNull { p -> p.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            return Result(
                v["beacons"]?.toIntOrNull() ?: return null, v["tunnels"]?.toIntOrNull() ?: return null,
                v["strongest"]?.toIntOrNull(), v["others"]?.toIntOrNull(), v["error"]?.toIntOrNull() ?: return null,
            )
        }
    }
}
