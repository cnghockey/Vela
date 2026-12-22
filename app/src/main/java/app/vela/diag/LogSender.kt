package app.vela.diag

import android.util.Log
import app.vela.core.nostr.Hex
import app.vela.core.nostr.NostrRelays
import app.vela.core.nostr.Schnorr
import app.vela.core.nostr.SealedLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.security.SecureRandom

/**
 * Settings > Diagnostics > "Send a log": hands [DiagExporter.json] to the maker of this build, with
 * no account and no file to carry over. Only on the user's tap. See [SealedLog] for what a relay
 * can see.
 */
object LogSender {
    /** The one who can read the logs. Phone build only: the secret half is on the computer this
     *  build is made on. */
    private const val READER = "9c1ebd657fc90761d846877b8eb83286981ff47b852f76ef3e732f6a3bf9a849"

    /** The log's short name once every part is on at least one relay, else null. */
    suspend fun send(http: OkHttpClient, json: String, relays: List<String> = NostrRelays.DEFAULT, reader: String = READER): String? = withContext(Dispatchers.IO) {
        val random = SecureRandom()
        val secret = generateSequence { ByteArray(32).also(random::nextBytes) }.first(Schnorr::validSecret)
        val id = Hex.encode(ByteArray(3).also(random::nextBytes))
        val events = SealedLog.events(json, Hex.decode(reader)!!, secret, id, System.currentTimeMillis() / 1000) ?: return@withContext null
        val took = events.map { e -> async { NostrRelays.publish(http, relays, e) } }.awaitAll()
        Log.i("VelaLog", "log $id: ${json.length} characters in ${events.size} part(s), relays that took each: $took")
        id.takeIf { took.all { it > 0 } }
    }
}
