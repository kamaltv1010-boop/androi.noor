package io.github.kamaltv1010boop.noor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// Cookies brought in (CookieImport): every form read, and each cookie set
/// where the site keeps it, with nothing of the same name left beside it.
class CookieImportTest {
    private val now = 1_800_000_000L
    private val page = "https://www.instagram.com/accounts/login/"

    /// The cookie a write sets, from its value ("name=value; Domain=…").
    private fun setNamed(writes: List<CookieImport.Write>, name: String) =
        writes.filter { it.counts && it.value.startsWith("$name=") && !it.value.contains("Max-Age=0") }

    @Test
    fun headerStringGoesOnTheWholeDomain() {
        val cookies = CookieImport.parse("sessionid=123%3Aabc; csrftoken=XYZ; ds_user_id=42", now)
        assertEquals(listOf("sessionid", "csrftoken", "ds_user_id"), cookies.map { it.name })
        assertEquals("123%3Aabc", cookies[0].value)
        val writes = CookieImport.writes(cookies, page, now)
        val session = setNamed(writes, "sessionid").single()
        assertTrue(session.value, session.value.contains("; Domain=instagram.com"))
        assertTrue(session.value.contains("; Path=/"))
        assertTrue(session.value.contains("; Secure"))
        // Kept, as a site keeps its session, not dropped when the app closes.
        assertTrue(session.value.contains("; Max-Age=${CookieImport.DEFAULT_LIFE}"))
        assertEquals("https://instagram.com/", session.url)
        // Refused there, it goes on the page's host.
        assertEquals("https://www.instagram.com/", session.fallback!!.url)
        assertFalse(session.fallback!!.value.contains("Domain="))
    }

    @Test
    fun theSameNameElsewhereIsRemovedFirst() {
        // The cause of ERR_TOO_MANY_REDIRECTS: a host-only sessionid on
        // www.instagram.com next to the site's on .instagram.com.
        val writes = CookieImport.writes(CookieImport.parse("sessionid=new", now), page, now)
        val index = writes.indexOfFirst { it.counts }
        val removals = writes.subList(0, index).map { it.url + " " + it.value }
        assertTrue(removals.toString(), removals.contains("https://www.instagram.com/ sessionid=; Max-Age=0; Path=/; Secure"))
        assertTrue(removals.contains("https://www.instagram.com/ sessionid=; Max-Age=0; Path=/; Domain=www.instagram.com; Secure"))
        assertTrue(removals.contains("https://instagram.com/ sessionid=; Max-Age=0; Path=/; Secure"))
        assertTrue(removals.contains("https://instagram.com/ sessionid=; Max-Age=0; Path=/; Domain=instagram.com; Secure"))
        assertEquals(4, index)
    }

    @Test
    fun importClearsTheSiteFirst() {
        val writes = CookieImport.importWrites(
            CookieImport.parse("sessionid=new; csrftoken=new", now), page,
            pageCookies = "csrftoken=old; mid=abc; ds_user_id=7", now = now,
        )
        val firstSet = writes.indexOfFirst { it.counts }
        val cleared = writes.subList(0, firstSet).map { it.value.substringBefore('=') }.toSet()
        assertTrue(cleared.toString(), cleared.containsAll(listOf("csrftoken", "mid", "ds_user_id", "sessionid")))
        // The page's paths too (/accounts/login/).
        assertTrue(writes.any { it.value == "mid=; Max-Age=0; Path=/accounts/login; Secure" })
        assertEquals(2, writes.count { it.counts })
    }

    @Test
    fun importForAnotherSiteKeepsThePageCookies() {
        val file = ".example.com\tTRUE\t/\tTRUE\t1900000000\tsid\tabc"
        val writes = CookieImport.importWrites(CookieImport.parse(file, now), page, "csrftoken=old", now)
        assertFalse(writes.any { it.value.startsWith("csrftoken=") })
    }

    @Test
    fun cookiesTxt() {
        val text = """
            # Netscape HTTP Cookie File
            # Written by Noor.

            #HttpOnly_.instagram.com	TRUE	/	TRUE	1900000000	sessionid	123%3Aabc
            www.example.com	FALSE	/app	FALSE	0	pref	dark=1
        """.trimIndent()
        val cookies = CookieImport.parse(text, now)
        assertEquals(2, cookies.size)
        val session = cookies[0]
        assertEquals("instagram.com", session.domain)
        assertFalse(session.hostOnly)
        assertTrue(session.httpOnly)
        assertEquals(true, session.secure)
        assertEquals(1_900_000_000L, session.expires)
        val pref = cookies[1]
        assertEquals("dark=1", pref.value)
        assertTrue(pref.hostOnly)
        assertTrue(pref.session)

        val writes = CookieImport.writes(cookies, page, now)
        val set = setNamed(writes, "sessionid").single()
        assertEquals("https://instagram.com/", set.url)
        // No longer than a browser keeps a cookie (400 days).
        assertTrue(set.value, set.value.contains("; Domain=instagram.com; Path=/; Max-Age=${CookieImport.DEFAULT_LIFE}; Secure; HttpOnly"))
        val prefSet = setNamed(writes, "pref").single()
        assertEquals("https://www.example.com/", prefSet.url)
        assertEquals("pref=dark=1; Path=/app", prefSet.value)
    }

    @Test
    fun cookiesTxtWithSpacesForTabs() {
        val cookies = CookieImport.parse(".instagram.com TRUE / TRUE 1900000000 csrftoken XYZ", now)
        assertEquals("csrftoken", cookies.single().name)
        assertEquals("XYZ", cookies.single().value)
    }

    @Test
    fun jsonOfCookieEditor() {
        val text = """
            [
              {"domain": ".instagram.com", "expirationDate": 1900000000.5, "hostOnly": false, "httpOnly": true,
               "name": "sessionid", "path": "/", "sameSite": "no_restriction", "secure": true, "session": false, "value": "1%3Aa"},
              {"domain": "www.instagram.com", "hostOnly": true, "httpOnly": false, "name": "wd", "path": "/",
               "sameSite": "lax", "secure": true, "session": true, "value": "390x844"}
            ]
        """.trimIndent()
        val cookies = CookieImport.parse(text, now)
        assertEquals(2, cookies.size)
        assertEquals("None", cookies[0].sameSite)
        assertEquals(1_900_000_000L, cookies[0].expires)
        assertTrue(cookies[1].session)
        assertTrue(cookies[1].hostOnly)
        val writes = CookieImport.writes(cookies, page, now)
        assertTrue(setNamed(writes, "sessionid").single().value.endsWith("; Secure; HttpOnly; SameSite=None"))
        val wd = setNamed(writes, "wd").single()
        assertEquals("wd=390x844; Path=/; Secure; SameSite=Lax", wd.value)
        assertNull(wd.fallback)
    }

    @Test
    fun jsonOfNoor() {
        // What Noor for iPhone and for Windows write.
        val text = """
            [{"domain": ".instagram.com", "expires": "2030-03-17T17:46:40Z", "hostOnly": false, "httpOnly": true,
              "name": "sessionid", "path": "/", "sameSite": "unspecified", "secure": true, "session": false, "value": "v"},
             {"domain": ".instagram.com", "expires": null, "hostOnly": false, "httpOnly": false,
              "name": "rur", "path": "/", "sameSite": "lax", "secure": true, "session": true, "value": "x"}]
        """.trimIndent()
        val cookies = CookieImport.parse(text, now)
        assertEquals(1_900_000_000L, cookies[0].expires)
        assertNull(cookies[0].sameSite)
        assertTrue(cookies[1].session)
        val rur = setNamed(CookieImport.writes(cookies, page, now), "rur").single()
        assertFalse(rur.value.contains("Max-Age"))
    }

    @Test
    fun setCookieLines() {
        val text = "Set-Cookie: csrftoken=abc; Domain=.instagram.com; expires=Wed, 17-Mar-2030 17:46:40 GMT; Max-Age=31449600; Path=/; Secure\n" +
            "ig_nrcb=1; Path=/; Secure"
        val cookies = CookieImport.parse(text, now)
        assertEquals(2, cookies.size)
        assertEquals("instagram.com", cookies[0].domain)
        // Max-Age wins over Expires.
        assertEquals(now + 31_449_600L, cookies[0].expires)
        // Without Domain, the host's alone.
        assertTrue(cookies[1].hostOnly)
        assertNull(cookies[1].domain)
        val nrcb = setNamed(CookieImport.writes(cookies, page, now), "ig_nrcb").single()
        assertEquals("https://www.instagram.com/", nrcb.url)
        assertFalse(nrcb.value.contains("Domain="))
    }

    @Test
    fun expiredAndBrokenAreLeftOut() {
        val cookies = CookieImport.parse("a=1; Max-Age=0; Path=/", now)
        assertTrue(CookieImport.writes(cookies, page, now).none { it.counts })
        assertTrue(CookieImport.parse("""{"value": "x="}""", now).isEmpty())
        assertTrue(CookieImport.parse("just some text", now).isEmpty())
        // A JSON line is not taken for name=value pairs.
        assertTrue(CookieImport.parse("\"value\": \"abc==\",", now).isEmpty())
    }

    @Test
    fun prefixesAndOtherHosts() {
        val writes = CookieImport.writes(CookieImport.parse("__Host-token=1; __Secure-id=2", now), "https://app.example.co.uk/x", now)
        val host = setNamed(writes, "__Host-token").single()
        assertEquals("https://app.example.co.uk/", host.url)
        assertEquals("__Host-token=1; Path=/; Max-Age=${CookieImport.DEFAULT_LIFE}; Secure", host.value)
        val secure = setNamed(writes, "__Secure-id").single()
        assertTrue(secure.value.contains("; Domain=example.co.uk"))
        assertEquals("example.co.uk", CookieImport.registrableDomain("app.example.co.uk"))
        assertEquals("example.ma", CookieImport.registrableDomain("www.example.ma"))
        assertEquals("192.168.1.1", CookieImport.registrableDomain("192.168.1.1"))
        val local = setNamed(CookieImport.writes(CookieImport.parse("a=1", now), "http://192.168.1.1/", now), "a").single()
        assertEquals("http://192.168.1.1/", local.url)
        assertFalse(local.value.contains("Domain="))
        assertFalse(local.value.contains("Secure"))
    }

    @Test
    fun removingTheSiteCookies() {
        assertEquals(listOf("csrftoken", "mid"), CookieImport.namesIn("csrftoken=a; mid=b; csrftoken=c"))
        val writes = CookieImport.removals(listOf("mid"), "https://www.instagram.com/")
        assertEquals(4, writes.size)
        assertTrue(writes.all { it.value.startsWith("mid=; Max-Age=0; Path=/") && !it.counts })
        assertNotNull(writes.find { it.url == "https://instagram.com/" && it.value.contains("Domain=instagram.com") })
    }
}
