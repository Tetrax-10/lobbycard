package tv.lobbycard

import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerTest {
    @Test fun legacyCacheDefaultsTo4KAndResolutionChangesResetRotation() {
        val saved = mapOf("address" to "host", "theme" to "COLOR", "file" to "a.jpg", "title" to "A")
        assertEquals("", companionSlot(saved, "host", Theme.COLOR, "B", size = Resolution.UHD))
        assertNull(companionSlot(saved, "host", Theme.COLOR, "B", size = Resolution.HD))
        val hd = saved + ("resolution" to Resolution.HD.name)
        assertEquals("", companionSlot(hd, "host", Theme.COLOR, "B", size = Resolution.HD))
        assertNull(companionSlot(hd, "host", Theme.COLOR, "B", size = Resolution.UHD))
    }

    private val server = Server("localhost:5000", Theme.DARK)

    @Test fun themeAndAction() {
        assertEquals("http://localhost:5000/api/wallpaper/status?theme=DARK", server.endpoint.toString())
        val card = server.parse("""{"title":"Test","imageUrl":"http://localhost:5000/image/Test.jpg?theme=DARK","actionUrl":"jellyfin://items/123","certification":"PG"}""")
        assertEquals("jellyfin://items/123", card.action)
        assertEquals("PG", card.certification)
        assertEquals("DARK", card.image.queryParameter("theme"))
    }

    @Test fun familyFilterAndCertificationInStatus() {
        val family = Server("localhost:5000", Theme.DARK, true)
        assertEquals("http://localhost:5000/api/wallpaper/status?theme=DARK&family=1",
            family.endpoint.toString())
        assertEquals("", server.parse("""{"title":"Test","imageUrl":"/image/Test.jpg"}""").certification)
    }

    @Test fun renderRequestContainsOnlyTypedIdsAndFamilySetting() {
        val body = org.json.JSONObject(renderBody(listOf(TitleId(true, 42, "jellyfin://items/private"),
            TitleId(false, 42)), true, Theme.COLOR))
        assertEquals(3, body.length())
        assertEquals("COLOR", body.getString("theme"))
        assertTrue(body.getBoolean("family"))
        assertEquals("movie/42", body.getJSONArray("titles").getString(0))
        assertEquals("tv/42", body.getJSONArray("titles").getString(1))
        assertFalse(body.toString().contains("private"))
    }

    @Test fun batchKeepsBothMatchingCardsInTvOrder() {
        val rows = """{"cards":[{"path":"tv/42","title":"Series","imageUrl":"/image/s.jpg"},
            {"path":"movie/42","title":"Film","imageUrl":"/image/f.jpg"},
            {"path":"movie/13","title":"Other","imageUrl":"/image/o.jpg"}]}"""
        val film = TitleId(true, 42)
        val cards = server.parseBatch(rows, listOf(film, TitleId(false, 42), film))
        assertEquals(listOf("Film", "Series"), cards.map { it.second.title })
    }

    @Test fun artworkVariantsStayDistinctThroughRequestsImportsAndRefresh() {
        val first = TitleId(true, 42, "jellyfin://items/demo", "/a.jpg")
        val second = first.copy(backdrop = "/b.jpg")
        val request = org.json.JSONObject(renderBody(listOf(first, second), false, Theme.DARK))
        assertEquals("movie/42/b.jpg", request.getJSONArray("titles").getString(1))
        assertFalse(request.toString().contains("demo"))
        val cards = server.parseBatch("""{"cards":[
          {"path":"movie/42/b.jpg","title":"Film","imageUrl":"/image/b.jpg"},
          {"path":"movie/42/a.jpg","title":"Film","imageUrl":"/image/a.jpg"}]}""", listOf(first, second))
        assertEquals(listOf("a.jpg", "b.jpg"), cards.map { it.second.image.pathSegments.last() })
        assertTrue(cards.all { it.second.action == first.action })
        val old = CachedCard("a.jpg", "Film", first.artworkKey, first.action)
        val fresh = TitleId(true, 7)
        assertEquals(fresh, batchOrder(listOf(TitleId(true, 42), fresh), listOf(old), 2).first())
    }

    @Test fun rejectsOtherHosts() {
        assertThrows(IllegalArgumentException::class.java) {
            server.parse("""{"title":"Test","imageUrl":"http://other.invalid/image/Test.jpg"}""")
        }
    }

    @Test fun ignoresUnsupportedActions() {
        assertNull(server.parse("""{"title":"Test","imageUrl":"/image/Test.jpg","actionUrl":"intent://test"}""").action)
    }

    @Test fun acceptsOnlyJellyfinItemLinks() {
        assertEquals("abcd-1234", jellyfinItemId("jellyfin://items/abcd-1234"))
        for (link in listOf(null, "", "jellyfin://items/", "jellyfin://items/1?x=2",
                "jellyfin://items/../../file", "intent://items/1")) {
            assertNull(jellyfinItemId(link))
        }
    }

    @Test fun localAddressesKeepHttpAndRemoteAddressesRequireHttps() {
        assertEquals("http://localhost:5000/", parseServerBase("localhost:5000").toString())
        assertEquals("http://192.168.1.20:5000/", parseServerBase("192.168.1.20:5000").toString())
        assertEquals("http://lobbycard:5000/", parseServerBase("lobbycard:5000").toString())
        assertEquals("http://[::1]:5000/", parseServerBase("[::1]:5000").toString())
        assertEquals("https://example.com/", parseServerBase("example.com").toString())
        assertEquals("https://example.com:8443/", parseServerBase("example.com:8443").toString())
        assertEquals("https://192.168.1.20:5000/", parseServerBase("https://192.168.1.20:5000").toString())
        assertTrue(isLocalServerHost("10.0.0.2"))
        assertTrue(isLocalServerHost("172.31.255.1"))
        assertFalse(isLocalServerHost("172.32.0.1"))
        assertFalse(isLocalServerHost("example.com"))
        for (address in listOf("", "http://example.com", "http://8.8.8.8:5000",
                "https://example.com/path", "user:pass@example.com", "https://example.com?x=1")) {
            assertThrows(IllegalArgumentException::class.java) { parseServerBase(address) }
        }
    }

    @Test fun tokenIsSentOnlyToConfiguredServerOrigin() {
        val token = "a".repeat(43)
        val secured = Server("https://tv.example.org", Theme.COLOR, token = token)
        assertEquals("Bearer $token", secured.request(secured.endpoint).header("Authorization"))
        assertNull(server.request(server.endpoint).header("Authorization"))
        assertEquals("https://tv.example.org", serverOriginKey("https://TV.EXAMPLE.ORG/"))
        assertNull(serverOriginKey("http://example.com"))
    }

    @Test fun httpErrorsDistinguishExpiredPairingFromOtherFailures() {
        assertTrue(serverHttpError(401) is ServerAuthException)
        assertTrue(serverHttpError(426).message!!.contains("HTTPS"))
        assertEquals("Server returned HTTP 500.", serverHttpError(500).message)
    }

    @Test fun pairingUsesHashedVerifierAndPollsWithoutLeakingItInTheChallenge() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            serverPairingChallenge("abc"))
        val verifier = newPairingVerifier()
        assertTrue(verifier.matches(Regex("[a-f0-9]{64}")))
        assertNotEquals(verifier, newPairingVerifier())
        assertEquals("Lobbycard on Fire TV", serverDeviceName("  Fire TV\u0001 "))
        assertEquals("Lobbycard on Android TV", serverDeviceName(null))
        assertEquals(80, serverDeviceName("x".repeat(120)).length)
    }

    private fun requestJson(request: Request): JSONObject {
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        return JSONObject(buffer.readUtf8())
    }

    @Test fun pairingStartAndPollProtectTheTokenWithTheVerifier() {
        val verifier = "v".repeat(64)
        var polls = 0
        val pairing = ServerPairing("https://tv.example.org") { request ->
            val body = requestJson(request)
            when (request.url.encodedPath) {
                "/api/pair/request" -> {
                    assertEquals(serverPairingChallenge(verifier), body.getString("challenge"))
                    assertEquals("Lobbycard on TV", body.getString("device"))
                    assertNull(request.header("Authorization"))
                    200 to JSONObject("""{"id":"0123456789abcdef0123456789abcdef",
                        "code":"ABCD-EFGH","expiresIn":300}""")
                }
                "/api/pair/token" -> {
                    assertEquals(verifier, body.getString("verifier"))
                    if (++polls == 1) 200 to JSONObject("""{"status":"pending"}""")
                    else 200 to JSONObject("""{"token":"${"t".repeat(43)}"}""")
                }
                else -> error(request.url.encodedPath)
            }
        }
        val started = pairing.start("Lobbycard on TV", verifier)
        assertEquals("ABCD-EFGH", started.code)
        assertEquals(300, started.expiresIn)
        assertNull(pairing.poll(started.id, verifier))
        assertEquals("t".repeat(43), pairing.poll(started.id, verifier))
    }

    @Test fun pairingRejectsPlainHttpAndReportsExpiredOrMissingAuth() {
        assertThrows(IllegalArgumentException::class.java) { ServerPairing("http://example.com") }
        val pairing = ServerPairing("https://tv.example.org") { 401 to JSONObject() }
        assertThrows(SourceError::class.java) { pairing.start("tv", "v".repeat(64)) }
        val expired = ServerPairing("https://tv.example.org") { 410 to JSONObject() }
        assertThrows(SourceError::class.java) { expired.poll("id", "v".repeat(64)) }
        val busy = ServerPairing("https://tv.example.org") { 429 to JSONObject() }
        assertTrue(runCatching { busy.start("tv", "v".repeat(64)) }.exceptionOrNull()!!.message!!.contains("Wait"))
    }

    @Test fun pairingRejectsMalformedResponses() {
        val badStart = listOf(
            """{"id":"short","code":"ABCD-EFGH","expiresIn":300}""",
            """{"id":"0123456789abcdef","code":"bad","expiresIn":300}""",
            """{"id":"0123456789abcdef","code":"ABCD-EFGH","expiresIn":5}""")
        for (reply in badStart) {
            val pairing = ServerPairing("https://tv.example.org") { 200 to JSONObject(reply) }
            assertThrows(SourceError::class.java) { pairing.start("tv", "v".repeat(64)) }
        }
        for (reply in listOf("""{"status":"approved","token":"bad"}""", """{"status":"ok"}""")) {
            val pairing = ServerPairing("https://tv.example.org") { 200 to JSONObject(reply) }
            assertThrows(SourceError::class.java) { pairing.poll("id", "v".repeat(64)) }
        }
    }

    @Test fun rotationKeepsDistinctTitlesWithinOneSource() {
        val saved = mapOf("address" to "host", "theme" to "COLOR", "file" to "a.jpg",
            "title" to "A", "previous_file" to "b.jpg", "previous_title" to "B")
        assertEquals("", companionSlot(saved, "host", Theme.COLOR, "C"))
        assertEquals("previous_", companionSlot(saved, "host", Theme.COLOR, "A"))
        assertNull(companionSlot(saved, "other", Theme.COLOR, "C"))
        assertNull(companionSlot(saved, "host", Theme.DARK, "C"))
        assertNull(companionSlot(saved, "host", Theme.COLOR, "C", Mode.STANDALONE))
        assertEquals("", companionSlot(saved + ("mode" to "STANDALONE"), "", Theme.COLOR, "C", Mode.STANDALONE))
    }
}
