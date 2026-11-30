package com.udemytv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastProtocolAndQrTest {

    @Test
    fun generatesValidChannelIdsAndUrls() {
        val ch = CastProtocol.generateChannelId()
        assertTrue(CastProtocol.isValidChannelId(ch))
        assertFalse(CastProtocol.isValidChannelId("invalid"))
        assertEquals(
            "https://rakeshbade.github.io/udemy-tv/#$ch",
            CastProtocol.buildRemoteCastUrl(ch)
        )
    }

    @Test
    fun parsesJsonAndPlainCastPayloads() {
        val urlCmd = CastProtocol.parsePayload(
            """{"url":"https://roku.udemy.com/course/abc/learn/lecture/123","autoPlay":true,"fullscreen":false}"""
        )
        assertTrue(urlCmd is CastProtocol.CastCommand.OpenUrl)
        val open = urlCmd as CastProtocol.CastCommand.OpenUrl
        assertEquals("https://roku.udemy.com/course/abc/learn/lecture/123", open.url)
        assertTrue(open.autoPlay)
        assertFalse(open.fullscreen)

        val plainCmd = CastProtocol.parsePayload("https://www.udemy.com/course/xyz/")
        assertTrue(plainCmd is CastProtocol.CastCommand.OpenUrl)

        val actionCmd = CastProtocol.parsePayload("""{"action":"play_pause"}""")
        assertEquals(CastProtocol.CastCommand.RemoteAction("play_pause"), actionCmd)

        assertNull(CastProtocol.parsePayload("javascript:alert(1)"))
        assertNull(CastProtocol.parsePayload("""{"action":"unknown"}"""))
    }

    @Test
    fun parsesNtfyMessageEventAndExtractsSharedUrls() {
        val ntfyLine = """{"id":"1","time":1700000000,"event":"message","topic":"utv-1234","message":"{\"url\":\"https://roku.udemy.com/course/foo/\"}"}"""
        val cmd = CastProtocol.parseNtfyEventLine(ntfyLine)
        assertTrue(cmd is CastProtocol.CastCommand.OpenUrl)
        assertEquals(
            "https://roku.udemy.com/course/foo/",
            (cmd as CastProtocol.CastCommand.OpenUrl).url
        )

        val keepalive = """{"id":"2","time":1700000010,"event":"keepalive"}"""
        assertNull(CastProtocol.parseNtfyEventLine(keepalive))

        assertEquals(
            "https://roku.udemy.com/course/bar/learn/lecture/1",
            CastProtocol.extractFirstWebUrl("Check out this course: https://roku.udemy.com/course/bar/learn/lecture/1.")
        )
        assertNull(CastProtocol.extractFirstWebUrl("no link here"))
    }

    @Test
    fun encodesQrMatrixWithValidFinderPatterns() {
        val url = "https://rakeshbade.github.io/udemy-tv/#utv-0123456789abcdef"
        val matrix = QrCodeGenerator.encode(url)
        // 59 bytes -> QR Version 4 (33x33)
        assertEquals(33, matrix.size)
        assertEquals(33, matrix[0].size)

        // Top-left 7x7 finder outer border & 3x3 center
        for (i in 0..6) {
            assertTrue(matrix[0][i])
            assertTrue(matrix[6][i])
            assertTrue(matrix[i][0])
            assertTrue(matrix[i][6])
        }
        assertTrue(matrix[3][3])
        assertFalse(matrix[1][1])
    }
}
