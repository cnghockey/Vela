package app.vela.core.net

/**
 * How long searches and Google requests take, kept on the phone so a "the search spins" report can
 * be read instead of guessed (user 2026-12-21). A line says what kind of request it was, which
 * network stack carried it, how long it took and how it ended. Never the words searched, a place, a
 * position or a URL, which is why it may run without the diagnostics switch. It leaves the phone
 * only inside a log the user sends or shares (`app/diag`).
 *
 * Two lists, so the many requests of a map pan cannot push out the searches.
 */
object NetTimes {
    const val KEEP_SEARCHES = 200
    const val KEEP_REQUESTS = 400

    private val searches = ArrayDeque<String>()
    private val requests = ArrayDeque<String>()

    /** The connection in use, in words ("wifi vpn"); the app sets it. */
    @Volatile var network: () -> String = { "" }

    /** Called after every line (the app saves on it). */
    @Volatile var onChange: (() -> Unit)? = null

    fun search(line: String) = add(searches, KEEP_SEARCHES, "$SEARCH$line")

    fun request(line: String) = add(requests, KEEP_REQUESTS, line)

    private fun add(to: ArrayDeque<String>, keep: Int, line: String) {
        val net = runCatching { network() }.getOrDefault("")
        put(to, keep, "${System.currentTimeMillis()} $line${if (net.isEmpty()) "" else " [$net]"}")
        onChange?.invoke()
    }

    @Synchronized private fun put(to: ArrayDeque<String>, keep: Int, line: String) {
        to.addLast(line.replace('\n', ' '))
        while (to.size > keep) to.removeFirst()
    }

    /** Every line, oldest first. */
    @Synchronized fun snapshot(): List<String> =
        (searches + requests).sortedBy { it.substringBefore(' ').toLongOrNull() ?: 0L }

    /** The lines of an earlier run, ahead of this run's. */
    @Synchronized fun restore(lines: List<String>) {
        val (s, r) = lines.partition { it.substringAfter(' ').startsWith(SEARCH) }
        for ((to, old, keep) in listOf(Triple(searches, s, KEEP_SEARCHES), Triple(requests, r, KEEP_REQUESTS))) {
            val all = (old + to).takeLast(keep)
            to.clear(); to.addAll(all)
        }
    }

    @Synchronized fun clear() { searches.clear(); requests.clear() }

    /** [e] in a few words, with no address in them. */
    fun why(e: Throwable): String =
        (e.javaClass.simpleName + " " + e.message.orEmpty().replace(URL, "(url)")).trim().take(120)

    /** What a line of the first list starts with. Upper case: "search" is also a kind of request. */
    private const val SEARCH = "SEARCH "
    private val URL = Regex("""https?://\S+""")
}
