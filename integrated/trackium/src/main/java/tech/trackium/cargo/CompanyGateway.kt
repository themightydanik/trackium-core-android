package tech.trackium.cargo

import java.io.IOException
import java.security.MessageDigest
import java.security.Signature
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.json.JSONArray
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader

internal object CompanyProtocol {
    val scopes = setOf("read", "shipments", "admin", "publish", "simulate")
    val audience = "trackium:core-company:v2:" + OfficialDeviceAccess.origin
    private val secret = Regex("[A-Za-z0-9_-]{43}")
    private val uuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")

    fun id(value: String): String = value.also { require(uuid.matches(it)) }
    fun token(value: String): String = value.also { require(secret.matches(it)) }
    fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    fun invitation(raw: String): String {
        require(raw.length <= 1024) { "This QR is not a company invitation." }
        val fields = mutableMapOf<String,String>()
        JsonReader(StringReader(raw)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(field !in fields &&
                    reader.peek() == if (field == "version") JsonToken.NUMBER else JsonToken.STRING)
                fields[field] = reader.nextString()
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
        }
        require(fields.keys == setOf("type", "version", "origin", "invitation") &&
            fields["type"] == "trackium-core-company" && fields["version"] == "2") {
            "This QR is not a supported company invitation."
        }
        require(fields["origin"] == OfficialDeviceAccess.origin) { "This Gateway is not trusted by Core." }
        return token(fields.getValue("invitation"))
    }

    fun calculation(stops: List<JSONObject>, profile: String): JSONObject {
        require(stops.size in 2..10) { "Choose a start, a destination and up to eight intermediate stops." }
        return JSONObject().put("origin",stops.first()).put("destination",stops.last())
            .put("waypoints",JSONArray(stops.drop(1).dropLast(1))).put("profile",profile)
    }

    fun message(operation: String, nonce: String, at: Long, payload: String) =
        listOf("trackium-core-device-v1", audience, operation, nonce, at.toString(), hash(payload.toByteArray()))
            .joinToString("\n").toByteArray()

    fun requestPayload(id: String, tenant: String, token: String, method: String, target: String, body: ByteArray) =
        listOf(id, tenant, hash(token.toByteArray()), method, target, hash(body)).joinToString("\n")
}

internal class CompanyFailure(val status: Int, message: String) : IOException(message)

internal class CompanyGateway(
    private val secure: SecureStore,
    private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
) {
    private val file = "company-connection"
    private val base64 = Base64.getUrlEncoder().withoutPadding()


    data class Invitation(val secret: String, val id: String, val tenant: String, val name: String, val expires: Long) {
        fun binding() = JSONObject().put("id", id).put("tenant_id", tenant)
        fun payload() = binding().put("invitation", secret)
        fun stored() = payload().put("name", name).put("expires", expires)
    }

    data class Proof(val key: String, val nonce: String, val at: Long, val signature: String)

    private fun proof(operation: String, payload: String): Proof {
        val key = OfficialDeviceAccess.key()
        val nonce = UUID.randomUUID().toString()
        val at = System.currentTimeMillis()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.privateKey)
            update(CompanyProtocol.message(operation, nonce, at, payload))
            sign()
        }
        return Proof(base64.encodeToString(key.certificate.publicKey.encoded), nonce, at, base64.encodeToString(signature))
    }

    fun fingerprint() = CompanyProtocol.hash(OfficialDeviceAccess.key().certificate.publicKey.encoded)
    fun state() = secure.read(file)
    fun name() = state().optString("name")
    fun connected() = state().has("session")
    fun validUntil() = state().optLong("expires")
    fun pending() = state().takeIf { it.has("invitation") }?.let {
        Invitation(it.getString("invitation"), it.getString("id"), it.getString("tenant_id"),
            it.getString("name"), it.getLong("expires"))
    }

    fun inspect(raw: String): Invitation {
        val secret = CompanyProtocol.invitation(raw)
        val result = exchange("POST", "/v1/core-company/inspect", JSONObject().put("invitation", secret))
        require(result.getString("origin") == OfficialDeviceAccess.origin &&
            result.getString("audience") == CompanyProtocol.audience)
        verifyAccess(result)
        return Invitation(secret, CompanyProtocol.id(result.getString("id")),
            CompanyProtocol.id(result.getString("tenant_id")), result.getString("company_name"), expiry(result))
    }

    @Synchronized
    fun register(invitation: Invitation) {
        check(!connected()) { "Disconnect the current company first." }
        check(invitation.expires > System.currentTimeMillis()) { "The invitation expired." }
        secure.write(file, invitation.stored())
        val result = pairing("register", invitation.payload().put("label", "Trackium Core"))
        check(result.getString("id") == invitation.id && result.getString("fingerprint") == fingerprint())
        secure.write(file, invitation.stored().put("registered", true))
    }

    @Synchronized
    fun claim(invitation: Invitation) {
        check(pending() == invitation) { "This invitation is no longer pending." }
        if (invitation.expires <= System.currentTimeMillis()) {
            clear()
            error("The invitation expired. Scan a new invitation.")
        }
        if (!state().optBoolean("registered")) {
            try { register(invitation) }
            catch (e: CompanyFailure) { if (e.status != 409) throw e }
        }
        val result = try {
            pairing("claim", invitation.payload())
        } catch (error: CompanyFailure) {
            if (error.status != 409) throw error
            try { pairing("renew", invitation.binding()) }
            catch (renew: CompanyFailure) { if (renew.status == 401 || renew.status == 409) throw error else throw renew }
        }
        storeSession(invitation.binding().put("name", invitation.name), result)
    }

    private fun expiry(result: JSONObject) = Instant.parse(result.getString("expires_at")).toEpochMilli()
        .also { check(it > System.currentTimeMillis()) { "Company access has expired." } }

    private fun verifyAccess(result: JSONObject) {
        val scopes = result.getJSONArray("scopes")
        require(result.getString("role") == "owner" &&
            (0 until scopes.length()).map(scopes::getString).toSet() == CompanyProtocol.scopes)
    }

    private fun storeSession(binding: JSONObject, result: JSONObject): JSONObject {
        verifyAccess(result)
        check(result.getString("id") == binding.getString("id") && result.getString("tenant_id") == binding.getString("tenant_id"))
        return binding.put("session", CompanyProtocol.token(result.getString("session")))
            .put("expires", expiry(result)).also { secure.write(file, it) }
    }

    private fun pairing(operation: String, input: JSONObject): JSONObject {
        val payload = input.toString()
        val proof = proof(operation, payload)
        return exchange("POST", "/v1/core-company/$operation", JSONObject().put("public_key", proof.key)
            .put("nonce", proof.nonce).put("timestamp", proof.at).put("payload", payload).put("signature", proof.signature))
    }

    private fun renew(saved: JSONObject): JSONObject {
        val binding = JSONObject().put("id", saved.getString("id")).put("tenant_id", saved.getString("tenant_id"))
        return try {
            val result = pairing("renew", binding)
            storeSession(binding.put("name", saved.getString("name")), result)
        } catch (e: CompanyFailure) {
            if (e.status in setOf(401,404)) clear()
            throw e
        }
    }

    @Synchronized
    fun call(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val saved = state()
        check(saved.has("session")) { "Connect a company to continue." }
        val session = if (saved.getLong("expires") <= System.currentTimeMillis()) renew(saved) else saved
        return try { signed(session, path, method, body) }
        catch (e: CompanyFailure) {
            if (path == "/v1/session" && e.status == 404) clear()
            if (e.status != 401) throw e
            val renewed = renew(session)
            try { signed(renewed, path, method, body) }
            catch (retry: CompanyFailure) {
                if (retry.status == 401) clear()
                throw retry
            }
        }
    }

    @Synchronized
    fun disconnect() {
        if (connected()) {
            try {
                check(call("/v1/session", "DELETE").getBoolean("revoked"))
            } catch (e: CompanyFailure) {
                if (e.status !in setOf(401,404) || connected()) throw e
            }
        }
        clear()
    }

    private fun clear() = secure.write(file, JSONObject())

    private fun signed(saved: JSONObject, path: String, method: String, body: JSONObject?): JSONObject {
        val id = saved.getString("id")
        val tenant = saved.getString("tenant_id")
        val token = saved.getString("session")
        val bytes = body?.toString()?.toByteArray() ?: ByteArray(0)
        val proof = proof("request", CompanyProtocol.requestPayload(id, tenant, token, method, path, bytes))
        return exchange(method, path, body, bytes, mapOf(
            "Id" to id, "Tenant" to tenant, "Session" to token, "Key" to proof.key,
            "Nonce" to proof.nonce, "Time" to proof.at.toString(), "Signature" to proof.signature
        ))
    }

    private fun exchange(method: String, path: String, body: JSONObject?,
        bytes: ByteArray? = body?.toString()?.toByteArray(), headers: Map<String, String> = emptyMap()): JSONObject {
        require(path.startsWith("/v1/") && !path.contains('#'))
        val url = (OfficialDeviceAccess.origin + path).toHttpUrl()
        check(url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "") == path)
        val request = Request.Builder().url(url).method(method, when {
            bytes != null && body != null -> bytes.toRequestBody("application/json".toMediaType())
            method == "POST" -> ByteArray(0).toRequestBody()
            else -> null
        })
        headers.forEach { (key, value) -> request.header("X-Trackium-Core-$key", value) }
        http.newCall(request.build()).execute().use { response ->
            val data = response.body?.byteStream()?.use { FieldRoads.bounded(it, 2_000_000) } ?: ByteArray(0)
            val value = runCatching { JSONObject(data.toString(Charsets.UTF_8)) }.getOrNull()
            if (!response.isSuccessful) throw CompanyFailure(response.code,
                value?.optString("error")?.take(200)?.ifBlank { null } ?: "Gateway could not complete the request.")
            return value ?: throw IOException("Gateway sent an unreadable response.")
        }
    }
}
