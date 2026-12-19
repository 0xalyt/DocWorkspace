package com.docworkspace.app

import com.docworkspace.app.core.PairingPayloadParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingPayloadTest {
    private val fingerprint = "a".repeat(64)

    @Test
    fun parsesABackwardCompatibleSingleRoutePayload() {
        val payload = PairingPayloadParser.parse(
            """{"v":1,"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint"}""",
        )

        assertEquals("https://192.168.1.20:47821", payload?.url)
        assertEquals(listOf("https://192.168.1.20:47821"), payload?.routes)
        assertEquals("123456", payload?.code)
        assertEquals(fingerprint, payload?.fingerprint)
    }

    @Test
    fun keepsEveryUsableRouteInOrderWithoutDuplicates() {
        val payload = PairingPayloadParser.parse(
            """
            {"v":1,"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint",
             "urls":["https://192.168.1.20:47821","https://10.0.0.8:47821","http://bad:47821","https://100.64.1.2:47821"]}
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                "https://192.168.1.20:47821",
                "https://100.64.1.2:47821",
                "https://10.0.0.8:47821",
            ),
            payload?.routes,
        )
    }

    @Test
    fun wireguardInterfaceEvidenceMakesAnRfc1918RoutePrivate() {
        val payload = PairingPayloadParser.parse(
            """
            {"v":1,"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint",
             "urls":["https://10.8.0.2:47821"],
             "route_info":[{"url":"https://10.8.0.2:47821","interface":"wg0"}]}
            """.trimIndent(),
        )

        assertEquals("wg0", payload?.routeInterfaces?.get("https://10.8.0.2:47821"))
        assertEquals("https://10.8.0.2:47821", payload?.routes?.get(1))
    }

    @Test
    fun rejectsPlainHttpAsThePrimaryRoute() {
        assertNull(
            PairingPayloadParser.parse(
                """{"url":"http://192.168.1.20:47821","code":"123456","fp":"$fingerprint"}""",
            ),
        )
    }

    @Test
    fun rejectsMalformedPairingSecrets() {
        assertNull(
            PairingPayloadParser.parse(
                """{"url":"https://192.168.1.20:47821","code":"12345","fp":"$fingerprint"}""",
            ),
        )
        assertNull(
            PairingPayloadParser.parse(
                """{"url":"https://192.168.1.20:47821","code":"123456","fp":"abc"}""",
            ),
        )
    }

    @Test
    fun carriesAValidRelayHintAndDropsMalformedOnes() {
        val parsed = PairingPayloadParser.parse(
            """{"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint","relay":"relay.example.com:7900"}""",
        )
        assertEquals("relay.example.com:7900", parsed?.relayAddress)

        val malformed = PairingPayloadParser.parse(
            """{"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint","relay":"not a valid address"}""",
        )
        assertNull(malformed?.relayAddress)

        val missing = PairingPayloadParser.parse(
            """{"url":"https://192.168.1.20:47821","code":"123456","fp":"$fingerprint"}""",
        )
        assertNull(missing?.relayAddress)
    }

    @Test
    fun rejectsJsonThatIsNotAPairingCode() {
        assertNull(PairingPayloadParser.parse("not json"))
        assertNull(PairingPayloadParser.parse("""{"hello":"world"}"""))
    }
}
