package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

/** Droidcast as one authorization server knows it. Kept after signing out, so the next sign-in doesn't register again. */
internal data class McpRegistration(val resource: String, val issuer: String, val clientId: String, val clientSecret: String?, val tokenUrl: String, val method: String) {
    fun encode(): String = JSONObject().put("resource", resource).put("issuer", issuer).put("clientId", clientId).put("clientSecret", clientSecret)
        .put("tokenUrl", tokenUrl).put("method", method).put("redirect", McpOAuth.REDIRECT).toString()
    companion object {
        fun decode(text: String): McpRegistration? = runCatching { JSONObject(text).run {
            McpRegistration(getString("resource"), getString("issuer"), getString("clientId"), opt("clientSecret") as? String, getString("tokenUrl"), getString("method"))
                .takeIf { getString("redirect") == McpOAuth.REDIRECT }
        } }.getOrNull()
    }
}

internal data class McpToken(val access: String, val refresh: String?, val expires: Long?) {
    /** Renewed a minute early, so a request doesn't start with a token that ends on the way. */
    fun due(now: Long) = expires != null && expires - now <= 60_000
    fun encode(): String = JSONObject().put("access", access).put("refresh", refresh).put("expires", expires).toString()
    companion object {
        fun decode(text: String): McpToken? = runCatching { JSONObject(text).run {
            McpToken(getString("access"), opt("refresh") as? String, if (has("expires")) getLong("expires") else null)
        } }.getOrNull()
    }
}

/** What the MCP server says about its sign-in. */
internal data class McpResourceInfo(val issuer: String, val scopes: List<String>?)
/** What the authorization server says about itself. */
internal data class McpAuthServer(val issuer: String, val authorizeUrl: String, val tokenUrl: String, val registerUrl: String?,
                                  val methods: List<String>?, val offline: Boolean, val sendsIssuer: Boolean)

/**
 * The decisions of browser sign-in for MCP servers, without network or storage. It follows the MCP authorization
 * specification 2025-11-25. Ported from Tinycast's MCPOAuth, MCPOAuthChallenge and MCPOAuthRequest (AGPL-3.0),
 * with stricter rules for the hosts that a server's metadata may name.
 */
internal object McpOAuth {
    const val SCHEME = BuildConfig.APPLICATION_ID
    const val REDIRECT = "$SCHEME:/oauth"
    private const val MAX_TOKEN = 16_384

    private fun invalid() = AiFailure("This server's sign-in details aren't valid, so Droidcast can't use them.")
    private fun unverified() = AiFailure("The answer from the sign-in page couldn't be verified, so Droidcast ignored it. Try again.")
    private fun JSONObject.text(name: String) = (opt(name) as? String)?.takeIf(String::isNotBlank)
    private fun JSONObject.texts(name: String): List<String>? = optJSONArray(name)?.let { list -> (0 until list.length()).mapNotNull { list.opt(it) as? String } }

    // Addresses

    /** An address named by metadata, checked before anything contacts it. [server] is the one the user typed. */
    fun address(value: String?, server: McpEndpoint): URI {
        val uri = value?.takeIf { it.length <= 2048 }?.let { runCatching { URI(it) }.getOrNull() }
        val host = uri?.host?.lowercase(Locale.ROOT)
        if (uri == null || host.isNullOrEmpty() || uri.port == 0 || uri.port > 65535 || uri.rawUserInfo != null || uri.rawFragment != null) throw invalid()
        if (!uri.scheme.equals("https", true)) {
            if (server.local && AiEndpoint.isLocalHttp(value)) return uri
            throw AiFailure("This server's sign-in uses an address without HTTPS, so Droidcast refused it.")
        }
        if (isPrivate(host) && !isPrivate(server.host)) throw AiFailure("This server's sign-in points into a private network ($host), so Droidcast refused it.")
        return uri
    }

    /** Anything but a public name: an IP address in any spelling, this device, or a name that only a local network knows. */
    private fun isPrivate(host: String): Boolean {
        val labels = host.removeSuffix(".").split('.')
        return labels.size < 2 || labels.last().firstOrNull()?.isLetter() != true || labels.last() in setOf("localhost", "local", "internal", "lan", "home", "corp", "intranet") ||
            labels.takeLast(2) == listOf("home", "arpa")
    }

    private fun origin(uri: URI) = "${uri.scheme.lowercase(Locale.ROOT)}://${uri.host.lowercase(Locale.ROOT)}${if (uri.port > 0) ":${uri.port}" else ""}"

    /** The server's own name for tokens (RFC 8707). A bare host has no slash. */
    fun resource(server: McpEndpoint): String = if (URI(server.url).rawPath == "/") server.url.dropLast(1) else server.url

    /** Where the server may describe its sign-in (RFC 9728). Always on the server itself. */
    fun resourceMetadataUrls(server: McpEndpoint, challenge: Map<String, String>): List<String> {
        challenge["resource_metadata"]?.let {
            if (!server.sameOrigin(address(it, server))) throw AiFailure("This server's sign-in details are on another host, so Droidcast refused them.")
            return listOf(it)
        }
        val uri = URI(server.url)
        return listOf(uri.rawPath.orEmpty().removeSuffix("/"), "").distinct().map { "${origin(uri)}/.well-known/oauth-protected-resource$it" }
    }

    /** Where an authorization server may describe itself (RFC 8414, then OpenID Connect). */
    fun serverMetadataUrls(issuer: String, server: McpEndpoint): List<String> {
        val uri = address(issuer, server)
        if (uri.rawQuery != null) throw invalid()
        val path = uri.rawPath.orEmpty().removeSuffix("/"); val origin = origin(uri)
        return listOf("$origin/.well-known/oauth-authorization-server$path", "$origin/.well-known/openid-configuration$path", "$origin$path/.well-known/openid-configuration").distinct()
    }

    // Metadata

    /** The Bearer part of a `WWW-Authenticate` header. A header that can't be read in full counts as absent. */
    fun challenge(header: String?): Map<String, String> {
        if (header == null || header.length > 16_384) return emptyMap()
        val fields = mutableMapOf<String, String>()
        var bearer = false; var at = 0
        // Read by hand, because a pattern for quoted text can overflow the stack on a hostile header.
        fun take(accept: (Char) -> Boolean): String { val start = at; while (at < header.length && accept(header[at])) at++; return header.substring(start, at) }
        while (true) {
            take { it == ',' || it.isWhitespace() }
            if (at == header.length) return fields
            val name = take { it.isLetterOrDigit() || it in "!#$%&'*+-.^_`|~" }.ifEmpty { return emptyMap() }
            val spaced = take(Char::isWhitespace).isNotEmpty()
            if (header.getOrNull(at) != '=') {
                if (!spaced && at < header.length && header[at] != ',') return emptyMap()
                if (bearer) return fields
                bearer = name.equals("Bearer", true)
                continue
            }
            at++; take(Char::isWhitespace)
            val value = if (header.getOrNull(at) == '"') buildString {
                while (true) when (val char = header.getOrNull(++at)) {
                    null -> return emptyMap()
                    '"' -> { at++; break }
                    '\\' -> append(header.getOrNull(++at) ?: return emptyMap())
                    else -> append(char)
                }
            } else take { it != ',' && it != '"' && !it.isWhitespace() }
            if (bearer && fields.put(name.lowercase(Locale.ROOT), value) != null) return emptyMap()
        }
    }

    fun parseResource(json: JSONObject, server: McpEndpoint): McpResourceInfo {
        // Like current MCP SDKs, a resource may describe the paths below it, but never a neighbour or another host.
        val named = address(json.text("resource"), server)
        fun path(uri: URI) = uri.rawPath.orEmpty().removeSuffix("/") + "/"
        if (!server.sameOrigin(named) || named.rawQuery != null || !path(URI(server.url)).startsWith(path(named)))
            throw AiFailure("This server's sign-in details are for another server, so Droidcast refused them.")
        val issuer = json.texts("authorization_servers")?.firstOrNull() ?: throw invalid()
        address(issuer, server)
        return McpResourceInfo(issuer, json.texts("scopes_supported"))
    }

    fun parseServer(json: JSONObject, issuer: String, server: McpEndpoint): McpAuthServer {
        val named = json.text("issuer") ?: throw invalid()
        // Google is named with a slash at the end and publishes its details without one.
        if (named.removeSuffix("/") != issuer.removeSuffix("/")) throw AiFailure("The sign-in service gave details for another service, so Droidcast refused them.")
        if (json.texts("code_challenge_methods_supported")?.contains("S256") != true) throw AiFailure("This sign-in service doesn't say that it supports PKCE with S256, which Droidcast needs.")
        val authorize = json.text("authorization_endpoint"); val token = json.text("token_endpoint"); val register = json.text("registration_endpoint")
        // Otherwise a hostile service could show a trusted site's page and collect that site's code itself.
        val page = address(authorize, server).host.lowercase(Locale.ROOT); val home = address(issuer, server).host.lowercase(Locale.ROOT)
        if (page != home && !page.endsWith(".$home") && !home.endsWith(".$page")) throw AiFailure("The sign-in service $home sends you to $page, which doesn't belong to it, so Droidcast refused it.")
        address(token, server); register?.let { address(it, server) }
        return McpAuthServer(named, authorize!!, token!!, register, json.texts("token_endpoint_auth_methods_supported"),
            json.texts("scopes_supported")?.contains("offline_access") == true, json.opt("authorization_response_iss_parameter_supported") == true)
    }

    /** What the server asked for, or else everything it lists. `offline_access` lets a service renew the sign-in. */
    fun scope(challenge: Map<String, String>, resource: McpResourceInfo, auth: McpAuthServer): String? {
        val scopes = challenge["scope"]?.split(' ') ?: resource.scopes.orEmpty()
        return (scopes + if (auth.offline) listOf("offline_access") else emptyList()).filter(String::isNotBlank).distinct().joinToString(" ").ifEmpty { null }
    }

    // Registration

    fun registrationRequest(): String = JSONObject().put("client_name", "Droidcast").put("application_type", "native").put("redirect_uris", JSONArray().put(REDIRECT))
        .put("grant_types", JSONArray().put("authorization_code").put("refresh_token")).put("response_types", JSONArray().put("code"))
        .put("token_endpoint_auth_method", "none").toString()

    fun parseRegistration(json: JSONObject?, resource: String, auth: McpAuthServer): McpRegistration {
        val id = json?.text("client_id")?.takeIf(::validClient)
        if (id == null || json.texts("redirect_uris")?.contains(REDIRECT) == false || json.text("token_endpoint_auth_method").let { it != null && it != "none" }) throw notRegistered()
        return McpRegistration(resource, auth.issuer, id, null, auth.tokenUrl, "none")
    }
    fun notRegistered() = AiFailure("This sign-in service didn't let Droidcast register itself. Edit this server and enter a client ID from the service.")

    fun typedClient(id: String, secret: String?, resource: String, auth: McpAuthServer): McpRegistration {
        val methods = auth.methods ?: listOf("client_secret_basic")
        val method = if (secret == null) "none" else listOf("client_secret_basic", "client_secret_post").firstOrNull { it in methods }
            ?: throw AiFailure("This sign-in service doesn't accept a client secret. Clear it and try again.")
        return McpRegistration(resource, auth.issuer, id, secret, auth.tokenUrl, method)
    }
    fun validClient(value: String) = value.length <= 2048 && value.all { it in ' '..'~' }

    // Authorization

    fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun codeChallenge(verifier: String) = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    private fun escape(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")
    private fun form(fields: Map<String, String>) = fields.entries.joinToString("&") { "${escape(it.key)}=${escape(it.value)}" }
    private fun decode(value: String) = try { URLDecoder.decode(value, "UTF-8") } catch (_: IllegalArgumentException) { throw unverified() }

    fun authorizeUrl(auth: McpAuthServer, registration: McpRegistration, codeChallenge: String, state: String, scope: String?): String {
        val fields = linkedMapOf("response_type" to "code", "client_id" to registration.clientId, "redirect_uri" to REDIRECT, "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256", "state" to state, "resource" to registration.resource)
        scope?.let { fields["scope"] = it }
        // The page may bring its own query, but none of the values that make this request ours.
        val own = auth.authorizeUrl.substringAfter('?', "").split('&').filter { it.isNotEmpty() && runCatching { decode(it.substringBefore('=')) }.getOrNull().let { name -> name != null && name != "scope" && name !in fields } }
        return auth.authorizeUrl.substringBefore('?') + "?" + (own + form(fields)).joinToString("&")
    }

    /** The one-time code from the browser's answer, once its address, state and issuer are ours. */
    fun callback(redirect: String, state: String, auth: McpAuthServer): String {
        if (!redirect.startsWith("$REDIRECT?")) throw unverified()
        val fields = mutableMapOf<String, String>()
        redirect.substringBefore('#').substringAfter('?').split('&').filter(String::isNotEmpty).forEach {
            if (fields.put(decode(it.substringBefore('=')), decode(it.substringAfter('=', ""))) != null) throw unverified()
        }
        if (!MessageDigest.isEqual(fields["state"].orEmpty().toByteArray(), state.toByteArray())) throw unverified()
        if (fields["iss"].let { if (it == null) auth.sendsIssuer else it != auth.issuer }) throw unverified()
        fields["error"]?.let { throw AiFailure(if (it == "access_denied") "Sign-in was declined." else "The sign-in page reported a problem${if (Regex("[a-z_]{1,40}").matches(it)) " ($it)" else ""}. Try again.") }
        return fields["code"]?.takeIf(String::isNotEmpty) ?: throw unverified()
    }

    // Tokens

    fun codeGrant(code: String, verifier: String) = mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier, "redirect_uri" to REDIRECT)
    fun refreshGrant(refresh: String) = mapOf("grant_type" to "refresh_token", "refresh_token" to refresh)

    /** The body of a token request, and its `Authorization` header if the client has one. */
    fun tokenRequest(registration: McpRegistration, grant: Map<String, String>): Pair<String, String?> {
        val fields = grant + mapOf("client_id" to registration.clientId, "resource" to registration.resource)
        val secret = registration.clientSecret ?: return form(fields) to null
        return if (registration.method == "client_secret_post") form(fields + ("client_secret" to secret)) to null
        else form(fields) to "Basic " + Base64.getEncoder().encodeToString("${escape(registration.clientId)}:${escape(secret)}".toByteArray())
    }

    fun parseToken(json: JSONObject?, previous: McpToken?, now: Long): McpToken {
        val access = json?.text("access_token"); val seconds = json?.opt("expires_in").let { if (it is String) it.toDoubleOrNull() ?: -1.0 else (it as? Number)?.toDouble() }
        if (json?.text("token_type")?.equals("Bearer", true) != true || access == null || access.length > MAX_TOKEN || access.any { it !in '!'..'~' } || seconds != null && !(seconds > 0))
            throw AiFailure("The sign-in service didn't return a token that Droidcast can use.")
        return McpToken(access, json.text("refresh_token")?.takeIf { it.length <= MAX_TOKEN } ?: previous?.refresh, seconds?.let { now + (it.coerceAtMost(315_360_000.0) * 1000).toLong() })
    }
}
