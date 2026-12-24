package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelBeaconsTest {
    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // type 00, power -18 dBm, the namespace Waze publishes (0xEDE5A7B1986E2BE4CA5A), a made-up number, two reserved bytes
    private val frame = hex("00 EE EDE5A7B1986E2BE4CA5A 0102030405FF 0000")

    @Test fun `reads the number of a tunnel beacon`() {
        assertEquals("0102030405ff", TunnelBeacons.instance(frame))
        assertEquals("the two reserved bytes may be missing", "0102030405ff", TunnelBeacons.instance(frame.copyOf(18)))
    }

    @Test fun `leaves out every other frame`() {
        assertNull(TunnelBeacons.instance(null))
        assertNull("too short", TunnelBeacons.instance(frame.copyOf(17)))
        assertNull("a telemetry frame", TunnelBeacons.instance(frame.copyOf().also { it[0] = 0x20 }))
        for (i in 2..11) assertNull("another namespace, byte $i", TunnelBeacons.instance(frame.copyOf().also { it[i] = (it[i] + 1).toByte() }))
    }

    @Test fun `the chip's filter takes the same frames`() {
        fun passes(f: ByteArray) = TunnelBeacons.FILTER.indices.all { (f[it].toInt() xor TunnelBeacons.FILTER[it].toInt()) and TunnelBeacons.MASK[it].toInt() and 0xFF == 0 }
        assertEquals(12, TunnelBeacons.FILTER.size)
        assertEquals(TunnelBeacons.FILTER.size, TunnelBeacons.MASK.size)
        assertTrue(passes(frame))
        assertTrue("any power", passes(frame.copyOf().also { it[1] = 4 }))
        assertFalse(passes(frame.copyOf().also { it[0] = 0x20 }))
        for (i in 2..11) assertFalse("byte $i", passes(frame.copyOf().also { it[i] = (it[i] + 1).toByte() }))
    }

    @Test fun `counts each beacon once and each tunnel once`() {
        val t = BeaconTally()
        assertTrue(t.add("a", -80, 1_000))
        assertFalse(t.add("a", -62, 2_000))
        assertFalse(t.add("b", -90, 61_000))
        assertTrue("more than a minute of silence", t.add("a", -70, 121_001))
        assertEquals(BeaconTally.Result(2, 2, -62, 9, 0), t.result(9, 0))
    }

    @Test fun `hearing nothing proves something only when the scan works`() {
        val none = BeaconTally()
        assertTrue(none.result(12, 0).proven)
        assertFalse("not one device heard", none.result(0, 0).proven)
        assertFalse("not measured", none.result(null, 0).proven)
        assertFalse("Android refused the scan", none.result(12, 2).proven)
        none.add("a", -70, 5)
        assertTrue(none.result(null, 0).proven)
    }

    @Test fun `a result reads back, and holds no beacon's number`() {
        val t = BeaconTally().apply { add("0102030405ff", -71, 5) }
        for (r in listOf(t.result(3, 0), BeaconTally().result(null, 6))) assertEquals(r, BeaconTally.parse("2026-12-24 " + r.line()))
        assertFalse(t.result(3, 0).line().contains("0102030405ff"))
        assertNull(BeaconTally.parse("nothing"))
    }
}
