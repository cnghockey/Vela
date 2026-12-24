package app.vela.net

import org.junit.Assert.assertEquals
import org.junit.Test

/** What Tor 0.4.9 answers on its control connection, read by [TorLink]. */
class TorAnswersTest {
    @Test fun theTunnelsPort() {
        assertEquals(61867, TorAnswers.port("\"127.0.0.1:61867\""))
        assertEquals(61867, TorAnswers.port("\"127.0.0.1:61867\" \"127.0.0.1:9\""))
        assertEquals("closed while its network is off", 0, TorAnswers.port(""))
        assertEquals(0, TorAnswers.port(null))
        assertEquals(0, TorAnswers.port("\"unix:/data/x\""))
    }

    @Test fun howFarTheStartIs() {
        assertEquals(75, TorAnswers.percent("NOTICE BOOTSTRAP PROGRESS=75 TAG=enough_dirinfo SUMMARY=\"Loaded enough directory info to build circuits\""))
        assertEquals(0, TorAnswers.percent("NOTICE BOOTSTRAP PROGRESS=0 TAG=starting SUMMARY=\"Starting\""))
        assertEquals(0, TorAnswers.percent(null))
    }
}
