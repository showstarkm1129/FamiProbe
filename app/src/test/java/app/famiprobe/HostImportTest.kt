package app.famiprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostImportTest {
    @Test
    fun picksFamiHostsFirstAndDropsNoise() {
        val csv = """
            IPProto,SrcIp,DstIp,DstPort,UID,App,Proto,Status,Info
            TCP,10.0.0.2,1.2.3.4,443,10200,jp.co.family.familymart_app,TLS,CLOSED,api.example-fami.jp
            TCP,10.0.0.2,1.2.3.5,443,10200,jp.co.family.familymart_app,TLS,CLOSED,app-measurement.com
            TCP,10.0.0.2,1.2.3.6,443,10200,jp.co.family.familymart_app,TLS,CLOSED,cdn.other.net
            TCP,10.0.0.2,1.2.3.6,443,10200,jp.co.family.familymart_app,TLS,CLOSED,cdn.other.net
            TCP,10.0.0.2,1.2.3.4,443,10200,jp.co.family.familymart_app,TLS,CLOSED,api.example-fami.jp
        """.trimIndent()
        val got = HostImport.extract(csv)
        assertEquals(listOf("api.example-fami.jp", "cdn.other.net"), got.map { it.host })
        assertTrue(got[0].suggested)
        assertEquals(2, got[0].count)
    }

    @Test
    fun skipsAlreadyTargeted() {
        assertEquals(emptyList<HostCandidate>(), HostImport.extract("www.family.co.jp", setOf("www.family.co.jp")))
    }

    @Test
    fun shortLabels() {
        assertEquals("api.famipay", HostImport.labelFor("api.famipay.jp"))
        assertEquals("family", HostImport.labelFor("www.family.co.jp"))
    }
}
