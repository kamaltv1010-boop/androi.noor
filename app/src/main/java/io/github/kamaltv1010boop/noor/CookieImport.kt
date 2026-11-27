package io.github.kamaltv1010boop.noor

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/// Cookies brought in from text or a file, in the forms people have them:
/// a header string ("name=value; name2=value2", as Noor exports a site's),
/// Set-Cookie lines, a cookies.txt file (Netscape's, as Noor for iPhone and
/// for Windows, curl, yt-dlp and the "cookies.txt" extensions write it), or
/// JSON (Noor's, Cookie-Editor's, EditThisCookie's).
///
/// Each cookie goes where the site keeps it. A site's own cookies are
/// mostly on its whole domain (".instagram.com"): one set on the page's host
/// alone ("www.instagram.com") would sit next to the site's of the same name,
/// the page would send both, and a site that finds two sessions, or two
/// csrftokens, sends the browser round in redirects without end
/// (ERR_TOO_MANY_REDIRECTS), as long as the second cookie stays. So a
/// cookie a header string brings is set on the page's whole domain, and
/// before any cookie is set, the others of its name it would be sent with
/// (on the page's host and on each domain up to its own, host-only or not)
/// are removed.
object CookieImport {
    /// A cookie as the text has it.
    data class Cookie(
        val name: String,
        val value: String,
        /// Its domain, without a leading dot; null when the text doesn't say
        /// (a header string, a Set-Cookie line without Domain): the page's.
        val domain: String? = null,
        /// Only for its host, not the subdomains: with no domain, the page's
        /// host; otherwise the page's whole domain.
        val hostOnly: Boolean = false,
        val path: String = "/",
        /// Null when the text doesn't say: secure on an https:// page.
        val secure: Boolean? = null,
        val httpOnly: Boolean = false,
        /// When it goes, in seconds since 1970; null when the text doesn't
        /// say: kept `DEFAULT_LIFE`, as a site keeps a session.
        val expires: Long? = null,
        /// Kept only while the app runs.
        val session: Boolean = false,
        /// "Lax", "Strict" or "None"; null: the browser's default.
        val sameSite: String? = null,
    )

    /// One CookieManager.setCookie(url, value). `fallback` is tried when the
    /// browser refuses it (a domain it won't give cookies to, such as a
    /// hosting service's, gets the cookie on the page's host instead), and a
    /// write that `counts` is a cookie set, not one removed.
    data class Write(val url: String, val value: String, val counts: Boolean = false, val fallback: Write? = null)

    /// What a header string's cookie is kept for: 400 days, the most a
    /// browser keeps one, as a site keeps its session.
    const val DEFAULT_LIFE = 400L * 24 * 60 * 60

    private val token = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")
    private val hostName = Regex("^[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)*$")
    private val attributes = setOf("domain", "path", "expires", "max-age", "secure", "httponly", "samesite", "priority", "partitioned", "version", "comment")

    /// The cookies in `text`, whatever its form. `now` is in seconds since 1970.
    fun parse(text: String, now: Long): List<Cookie> {
        val trimmed = text.removePrefix("﻿").trim()
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            parseJson(trimmed)?.let { return it }
        }
        val lines = trimmed.lines()
        val netscape = lines.mapNotNull(::netscapeLine)
        if (netscape.isNotEmpty()) return netscape
        return lines.flatMap { headerLine(it, now) }
    }

    /// The writes of an import on a page at `pageUrl`, which sends
    /// `pageCookies` (CookieManager.getCookie's header string): when the
    /// import has cookies for the page's site, the site's cookies go first,
    /// so the site finds the session brought in and nothing left of another
    /// (an old account's id, a cookie of the same name on another domain);
    /// then the cookies, each as `writes` sets it.
    fun importWrites(cookies: List<Cookie>, pageUrl: String, pageCookies: String?, now: Long): List<Write> {
        val pageHost = Urls.host(pageUrl)?.trimEnd('.') ?: return emptyList()
        val forPage = cookies.any { it.domain == null || Urls.within(pageHost, it.domain) }
        val clearing = if (forPage) removals(namesIn(pageCookies), pageUrl) else emptyList()
        return clearing + writes(cookies, pageUrl, now)
    }

    /// The writes that set `cookies` for a page at `pageUrl`: for each, the
    /// removal of the others of its name it would be sent with, then the
    /// cookie. A cookie already expired is left out.
    fun writes(cookies: List<Cookie>, pageUrl: String, now: Long): List<Write> {
        val pageHost = Urls.host(pageUrl)?.trimEnd('.') ?: return emptyList()
        val pageSecure = Urls.scheme(pageUrl) == "https"
        val pageSite = registrableDomain(pageHost)
        val out = ArrayList<Write>()
        for (cookie in cookies) {
            if (!cookie.session && cookie.expires != null && cookie.expires <= now) continue
            if (!isValue(cookie.value)) continue
            val prefixedHost = cookie.name.startsWith("__Host-")
            val explicit = cookie.domain?.takeIf { isDomain(it) }
            if (cookie.domain != null && explicit == null) continue
            var hostOnly = cookie.hostOnly || prefixedHost || (explicit ?: pageHost).let { isIp(it) || !it.contains('.') }
            val domain = explicit ?: if (hostOnly) pageHost else pageSite
            if (isIp(domain) || !domain.contains('.')) hostOnly = true
            val path = if (prefixedHost) "/" else cookie.path.takeIf { it.startsWith("/") } ?: "/"
            val sameSite = cookie.sameSite
            val secure = cookie.secure ?: pageSecure || prefixedHost || cookie.name.startsWith("__Secure-") || sameSite == "None"
            val scheme = if (secure || pageSecure) "https" else "http"
            val secureAttribute = if (secure) "; Secure" else ""

            // The cookies of this name it would be sent with.
            val hosts = LinkedHashSet<String>()
            if (!hostOnly && Urls.within(pageHost, domain)) hosts.addAll(chain(pageHost, domain))
            hosts.add(domain)
            for (host in hosts) {
                out += Write("$scheme://$host/", "${cookie.name}=; Max-Age=0; Path=$path$secureAttribute")
                if (!isIp(host) && host.contains('.')) {
                    out += Write("$scheme://$host/", "${cookie.name}=; Max-Age=0; Path=$path; Domain=$host$secureAttribute")
                }
            }

            val rest = buildString {
                append("; Path=").append(path)
                if (!cookie.session) {
                    val expires = cookie.expires ?: (now + DEFAULT_LIFE)
                    append("; Max-Age=").append(maxOf(1L, minOf(expires - now, DEFAULT_LIFE)))
                }
                append(secureAttribute)
                if (cookie.httpOnly) append("; HttpOnly")
                if (sameSite != null) append("; SameSite=").append(sameSite)
            }
            val url = "$scheme://$domain/"
            val pair = "${cookie.name}=${cookie.value}"
            out += if (hostOnly) {
                Write(url, pair + rest, counts = true)
            } else {
                // A domain the browser refuses (a public suffix the guess of
                // the page's domain took for a site): the page's host alone.
                val fallbackHost = if (Urls.within(pageHost, domain)) pageHost else domain
                Write(url, "$pair; Domain=$domain$rest", counts = true, fallback = Write("$scheme://$fallbackHost/", pair + rest, counts = true))
            }
        }
        return out
    }

    /// The writes that remove the cookies named `names` a page at `pageUrl`
    /// sends: on its host and each domain up to its site's, host-only or not,
    /// on the paths of the page's address.
    fun removals(names: Collection<String>, pageUrl: String): List<Write> {
        val pageHost = Urls.host(pageUrl)?.trimEnd('.') ?: return emptyList()
        val scheme = if (Urls.scheme(pageUrl) == "https") "https" else "http"
        val secureAttribute = if (scheme == "https") "; Secure" else ""
        val hosts = chain(pageHost, registrableDomain(pageHost))
        val paths = pathsOf(pageUrl)
        val out = ArrayList<Write>()
        for (name in names.filter { token.matches(it) }.distinct()) {
            for (host in hosts) for (path in paths) {
                out += Write("$scheme://$host/", "$name=; Max-Age=0; Path=$path$secureAttribute")
                if (!isIp(host) && host.contains('.')) {
                    out += Write("$scheme://$host/", "$name=; Max-Age=0; Path=$path; Domain=$host$secureAttribute")
                }
            }
        }
        return out
    }

    /// The names in a Cookie header string ("a=1; b=2"), as CookieManager.getCookie gives it.
    fun namesIn(header: String?): List<String> =
        header.orEmpty().split(';').mapNotNull { pair(it)?.first }.distinct()

    /// The domain a site keeps its cookies on, from its host: the last two
    /// labels, or three under a country's second level (example.co.uk,
    /// example.co.ma). A guess: a domain the browser refuses is caught by
    /// the write's fallback.
    fun registrableDomain(host: String): String {
        if (isIp(host)) return host
        val labels = host.trimEnd('.').split('.')
        if (labels.size <= 2) return labels.joinToString(".")
        val secondLevel = setOf("co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gob", "nic", "mil", "ltd", "plc", "sch", "info", "biz")
        val take = if (labels.last().length == 2 && labels[labels.size - 2] in secondLevel) 3 else 2
        return labels.takeLast(take).joinToString(".")
    }

    // MARK: - Forms

    /// A JSON array of cookies, or an object holding one ("cookies") or
    /// being one; null if `text` isn't JSON.
    private fun parseJson(text: String): List<Cookie>? {
        val list = try {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text).let { it.optJSONArray("cookies") ?: JSONArray().put(it) }
        } catch (e: Exception) {
            return null
        }
        val cookies = ArrayList<Cookie>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val name = item.optString("name", "").trim()
            if (!token.matches(name)) continue
            val rawDomain = item.optString("domain", "").trim().lowercase()
            val domain = rawDomain.removePrefix(".").trimEnd('.').ifEmpty { null }
            val hostOnly = when {
                domain == null -> false
                item.has("hostOnly") && !item.isNull("hostOnly") -> item.optBoolean("hostOnly")
                else -> !rawDomain.startsWith(".")
            }
            val session = item.optBoolean("session", false)
            val expires = if (session) null else expiryOf(item)
            cookies += Cookie(
                name = name,
                value = item.optString("value", ""),
                domain = domain,
                hostOnly = hostOnly,
                path = item.optString("path", "/").ifEmpty { "/" },
                secure = if (item.has("secure") && !item.isNull("secure")) item.optBoolean("secure") else null,
                httpOnly = item.optBoolean("httpOnly", false),
                expires = expires,
                session = session || (expires == null && domain != null && hasNoExpiry(item)),
                sameSite = sameSiteOf(item.optString("sameSite", "")),
            )
        }
        return cookies
    }

    /// Whether a JSON cookie says it has no end (an expiry key there, empty).
    private fun hasNoExpiry(item: JSONObject): Boolean =
        listOf("expirationDate", "expires", "expiry").any { item.has(it) && item.isNull(it) }

    private fun expiryOf(item: JSONObject): Long? {
        for (key in listOf("expirationDate", "expires", "expiry", "expiresDate")) {
            if (!item.has(key) || item.isNull(key)) continue
            val raw = item.get(key)
            val number = (raw as? Number)?.toDouble() ?: raw.toString().trim().toDoubleOrNull()
            if (number != null) return seconds(number)
            dateOf(raw.toString())?.let { return it }
        }
        return null
    }

    /// Seconds from a number of seconds, or of milliseconds (a value too big
    /// for seconds); null for none (0 or less).
    private fun seconds(number: Double): Long? {
        val value = if (number > 100_000_000_000.0) number / 1000 else number
        return value.toLong().takeIf { it > 0 }
    }

    /// A line of a cookies.txt file: domain, whether its subdomains get it,
    /// path, secure, expiry (0: while the app runs), name, value, separated
    /// by tabs (or, copied where tabs were lost, by spaces); an HttpOnly
    /// one's domain starts with "#HttpOnly_".
    private fun netscapeLine(line: String): Cookie? {
        var rest = line.trimEnd('\r')
        var httpOnly = false
        if (rest.startsWith("#HttpOnly_")) {
            httpOnly = true
            rest = rest.removePrefix("#HttpOnly_")
        } else if (rest.isBlank() || rest.trimStart().startsWith("#")) {
            return null
        }
        var fields = rest.split('\t')
        var joiner = "\t"
        if (fields.size < 7) {
            fields = rest.trim().split(Regex("\\s+"))
            joiner = " "
        }
        if (fields.size < 7) return null
        val flag = { text: String -> text.equals("TRUE", ignoreCase = true) }
        val isFlag = { text: String -> text.equals("TRUE", ignoreCase = true) || text.equals("FALSE", ignoreCase = true) }
        if (!isFlag(fields[1]) || !isFlag(fields[3])) return null
        val expiry = fields[4].toDoubleOrNull() ?: return null
        val name = fields[5]
        if (!token.matches(name)) return null
        val domain = fields[0].trim().lowercase().removePrefix(".").trimEnd('.')
        if (domain.isEmpty()) return null
        val expires = seconds(expiry)
        return Cookie(
            name = name,
            value = fields.drop(6).joinToString(joiner),
            domain = domain,
            hostOnly = !flag(fields[1]),
            path = fields[2].ifEmpty { "/" },
            secure = flag(fields[3]),
            httpOnly = httpOnly,
            expires = expires,
            session = expires == null,
        )
    }

    /// A line of a header string ("name=value; name2=value2", maybe after
    /// "Cookie:"), or a Set-Cookie line ("name=value; Domain=…; Path=/;
    /// Secure", maybe after "Set-Cookie:"), told apart by its attributes.
    private fun headerLine(line: String, now: Long): List<Cookie> {
        val rest = line.trim().replaceFirst(Regex("^(set-)?cookie\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        if (rest.isEmpty() || rest.startsWith("#")) return emptyList()
        val parts = rest.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        val isSetCookie = parts.drop(1).any { it.substringBefore('=').trim().lowercase() in attributes }
        if (!isSetCookie) return parts.mapNotNull { part -> pair(part)?.let { Cookie(it.first, it.second) } }

        val (name, value) = pair(parts[0]) ?: return emptyList()
        var domain: String? = null
        var path = "/"
        var secure: Boolean? = null
        var httpOnly = false
        var maxAge: Long? = null
        var expires: Long? = null
        var sameSite: String? = null
        for (attribute in parts.drop(1)) {
            val key = attribute.substringBefore('=').trim().lowercase()
            val text = attribute.substringAfter('=', "").trim()
            when (key) {
                "domain" -> domain = text.lowercase().removePrefix(".").trimEnd('.').ifEmpty { null }
                "path" -> path = text.ifEmpty { "/" }
                "max-age" -> text.toLongOrNull()?.let { maxAge = now + it }
                "expires" -> expires = dateOf(text)
                "secure" -> secure = true
                "httponly" -> httpOnly = true
                "samesite" -> sameSite = sameSiteOf(text)
            }
        }
        val end = maxAge ?: expires
        return listOf(
            Cookie(
                name = name,
                value = value,
                domain = domain,
                // Without Domain, a Set-Cookie line's cookie is its host's alone.
                hostOnly = domain == null,
                path = path,
                secure = secure,
                httpOnly = httpOnly,
                // Max-Age=0 or a past date: already gone (left out by `writes`).
                expires = end,
                session = end == null,
                sameSite = sameSite,
            ),
        )
    }

    // MARK: - Parts

    /// "name=value" as a name (a cookie name's characters only) and a value.
    private fun pair(text: String): Pair<String, String>? {
        val equals = text.indexOf('=')
        if (equals <= 0) return null
        val name = text.substring(0, equals).trim()
        if (!token.matches(name)) return null
        return Pair(name, text.substring(equals + 1).trim())
    }

    /// Whether a value can be written in a Set-Cookie line as it is.
    private fun isValue(value: String): Boolean =
        value.none { it == ';' || it == '\r' || it == '\n' || it.code < 0x20 && it != '\t' || it.code == 0x7f }

    private fun isDomain(domain: String): Boolean = isIp(domain) || hostName.matches(domain)

    private fun isIp(host: String): Boolean =
        host.contains(':') || host.startsWith('[') || Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)

    /// The hosts from `host` up to `domain`, both included ("a.b.example.com"
    /// to "example.com": a.b.example.com, b.example.com, example.com).
    private fun chain(host: String, domain: String): List<String> {
        if (!Urls.within(host, domain)) return listOf(domain)
        val hosts = ArrayList<String>()
        var current = host
        while (true) {
            hosts += current
            if (current == domain || !current.contains('.')) break
            current = current.substringAfter('.')
        }
        return hosts
    }

    /// "/" and the folders of a page's path ("/accounts/login/": /, /accounts, /accounts/login).
    private fun pathsOf(url: String): List<String> {
        val path = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*(/[^?#]*)?").find(url)?.groupValues?.get(1).orEmpty()
        val paths = linkedSetOf("/")
        var current = ""
        for (segment in path.split('/').filter { it.isNotEmpty() }.take(6)) {
            current += "/$segment"
            paths += current
        }
        return paths.toList()
    }

    private fun sameSiteOf(text: String): String? = when (text.trim().lowercase()) {
        "none", "no_restriction" -> "None"
        "lax" -> "Lax"
        "strict" -> "Strict"
        else -> null
    }

    /// A date as cookies and files write it: RFC 1123 ("Wed, 21 Oct 2026
    /// 07:28:00 GMT", also with dashes), or ISO 8601; in seconds since 1970.
    private fun dateOf(text: String): Long? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        try { return Instant.parse(trimmed).epochSecond } catch (e: Exception) {}
        try { return OffsetDateTime.parse(trimmed).toEpochSecond() } catch (e: Exception) {}
        val spaced = trimmed.replace('-', ' ').replace(Regex("\\s+"), " ")
        for (candidate in listOf(trimmed, spaced)) {
            try { return ZonedDateTime.parse(candidate, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() } catch (e: Exception) {}
        }
        return null
    }
}
