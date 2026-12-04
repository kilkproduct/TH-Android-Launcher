package org.touhou.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Th09NetplayProtocolTest {

    @Test
    fun `encodes and parses upstream netplay relay JSON messages accurately`() {
        val create = Th09NetplayProtocol.encodeCreate("build-1", unlocked = 65535, difficulty = 1, focus = 0)
        assertTrue(create.contains(""""type":"create""""))
        assertTrue(create.contains(""""unlocked":65535"""))

        val join = Th09NetplayProtocol.encodeJoin(" a1b2c3d4e5f6 ", "build-1", unlocked = 31, difficulty = 2, focus = 1)
        assertTrue(join.contains(""""code":"A1B2C3D4E5F6""""))

        assertEquals(
            Th09NetplayProtocol.Incoming.Room("A1B2C3D4E5F6", 0),
            Th09NetplayProtocol.parseIncoming("""{"type":"room","code":"A1B2C3D4E5F6","side":0}""")
        )
        assertEquals(
            Th09NetplayProtocol.Incoming.Prepare(seed = 1234, unlocked = 31, difficulty = 1, focus = 2),
            Th09NetplayProtocol.parseIncoming("""{"type":"prepare","seed":1234,"unlocked":31,"difficulty":1,"focus":2}""")
        )
        assertEquals(
            Th09NetplayProtocol.Incoming.Start,
            Th09NetplayProtocol.parseIncoming("""{"type":"start"}""")
        )
        assertEquals(
            Th09NetplayProtocol.Incoming.Input(frame = 42, keys = 0x15, moving = 1, x = -2.5f, y = 1.25f),
            Th09NetplayProtocol.parseIncoming("""{"type":"input","frame":42,"keys":21,"moving":1,"x":-2.5,"y":1.25}""")
        )
        assertEquals(
            Th09NetplayProtocol.Incoming.Error("Simulation states differ"),
            Th09NetplayProtocol.parseIncoming("""{"type":"error","message":"Simulation states differ"}""")
        )
        assertEquals(
            Th09NetplayProtocol.Incoming.Ended,
            Th09NetplayProtocol.parseIncoming("""{"type":"ended"}""")
        )
        assertNull(Th09NetplayProtocol.parseIncoming("""{"type":"input","frame":1,"keys":99999}"""))
    }

    @Test
    fun `validates RFC 6455 accept digest room codes and relay URLs`() {
        // RFC 6455 Section 1.3 official test vector.
        assertEquals(
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
            Th09NetplayProtocol.webSocketAccept("dGhlIHNhbXBsZSBub25jZQ==")
        )
        assertTrue(Th09NetplayProtocol.isValidRoomCode("0123456789ab"))
        assertFalse(Th09NetplayProtocol.isValidRoomCode("SHORT"))
        assertFalse(Th09NetplayProtocol.isValidRoomCode("ZZZZZZZZZZZZ"))

        assertEquals(
            "wss://relay.example.com/netplay",
            Th09NetplayProtocol.normalizeRelayUri("relay.example.com")?.toString()
        )
        assertEquals(
            "ws://192.168.1.10:8080/netplay",
            Th09NetplayProtocol.normalizeRelayUri("http://192.168.1.10:8080")?.toString()
        )
    }
}
