package network.sentinel.dvpn.core.sentinel.nodeapi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.auth.SentinelAuth
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import network.sentinel.dvpn.core.sentinel.model.HealthResponse
import network.sentinel.dvpn.core.sentinel.model.OpenSessionRequestBody
import network.sentinel.dvpn.core.sentinel.model.OpenSessionResponse
import network.sentinel.dvpn.core.sentinel.model.PeerRequestBody
import network.sentinel.dvpn.core.sentinel.model.CredentialBody
import network.sentinel.dvpn.core.sentinel.model.SessionStatusResponse
import network.sentinel.dvpn.core.sentinel.model.SessionTermsBody
import network.sentinel.dvpn.core.sentinel.model.SignedMetadataEnvelope
import network.sentinel.dvpn.core.sentinel.model.PositionInfo
import network.sentinel.dvpn.core.sentinel.model.VoucherBody
import network.sentinel.dvpn.core.sentinel.model.VoucherRequestBody
import network.sentinel.dvpn.core.sentinel.voucher.SignedVoucher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Error returned by a Sentinel node HTTP API for non-2xx responses.
 *
 * @param httpStatus HTTP status code (for example 402).
 * @param code optional machine-readable error code from the response body.
 */
class SentinelApiException(
    val httpStatus: Int,
    val code: String?,
    message: String,
) : Exception(message) {

    /**
     * Human-friendly, non-technical explanation of the failure, mapped from
     * the protocol error taxonomy (§8): HTTP status + machine code.
     */
    val friendlyMessage: String
        get() = when {
            httpStatus == 400 && code == "invalid_voucher_signature" ->
                "The node rejected the payment voucher signature"
            httpStatus == 400 && code == "voucher_exceeds_escrow" ->
                "Payment voucher exceeds the locked escrow"
            httpStatus == 400 && code == "terms_rejected" ->
                "The node rejected the agreed pricing terms"
            httpStatus == 401 ->
                "The node did not accept this session key (unauthorized)"
            httpStatus == 402 ->
                "Not enough locked funds for this session (payment required)"
            httpStatus == 404 && code == "channel_not_open" ->
                "This channel is no longer open on the node"
            httpStatus == 404 ->
                "The session or channel was not found on the node"
            httpStatus == 409 && code == "peer_limit_reached" ->
                "The node is at full capacity — try another node"
            httpStatus == 409 && code == "channel_node_stale" ->
                "The node restarted and this channel is stale — a new channel is needed"
            httpStatus == 429 ->
                "The node is rate limiting requests — retrying shortly"
            httpStatus >= 500 ->
                "The node had an internal error — try again or pick another node"
            else -> message ?: "node request failed (HTTP $httpStatus)"
        }
}

/**
 * HTTP client for the Sentinel node REST API (`/v1/health`, `/v1/metadata`,
 * `/v1/sessions`, `/v1/channels`).
 *
 * TLS trust: node APIs are typically reached over HTTPS with self-signed
 * certificates on raw IP addresses. Authenticity is NOT provided by the
 * system CA chain but by the on-chain metadata signature (the node PDA's
 * signed metadata names the API URL) plus the optional `tls_sha256` pin in
 * the metadata. This client therefore installs a trust-all SSL socket
 * factory and hostname verifier, one cached client per host.
 *
 * All methods return [Result] and never throw for expected failures.
 */
class NodeApiClient(
    private val baseClientBuilder: () -> OkHttpClient = {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            // Bound the WHOLE call. OkHttp's readTimeout resets per read, so
            // a half-open node dripping one byte every <20s hung metadata /
            // openSession forever with no Failed event — the "Connect does
            // nothing" symptom. callTimeout caps DNS+connect+TLS+body.
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    },
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val jsonMediaType = "application/json".toMediaType()

    private val clientsByHost = ConcurrentHashMap<String, OkHttpClient>()

    /**
     * Returns a (cached) OkHttp client for [uri] whose host uses a trust-all
     * TLS configuration (see class KDoc). Plain HTTP URIs share the base
     * client.
     */
    internal fun clientFor(uri: String): OkHttpClient {
        val httpUrl = uri.toHttpUrl()
        return clientsByHost.getOrPut(httpUrl.host) {
            val base = baseClientBuilder()
            if (httpUrl.isHttps) {
                val trustManager = AcceptAllTrustManager()
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf(trustManager), SecureRandom())
                base.newBuilder()
                    .sslSocketFactory(sslContext.socketFactory, trustManager)
                    .hostnameVerifier { _, _ -> true }
                    .build()
            } else {
                base
            }
        }
    }

    // ------------------------------------------------------------------
    // Endpoints
    // ------------------------------------------------------------------

    /** `GET /v1/health` — no authentication. */
    suspend fun health(uri: String): Result<HealthResponse> =
        execute(uri, "/v1/health") { body -> json.decodeFromBody<HealthResponse>(body) }

    /**
     * `GET /v1/health` with a per-call timeout override, used by node
     * discovery probes that need a tighter budget than the default client.
     *
     * @param scheme "https" or "http", derived from the node URI by the
     * caller (kept explicit to avoid re-parsing).
     */
    suspend fun healthWithTimeout(
        uri: String,
        scheme: String,
        timeoutMs: Long,
    ): Result<HealthResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val url = uri.trimEnd('/') + "/v1/health"
            val request = Request.Builder().url(url).get().build()
            val client = clientFor(uri).newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseErrorResponse(response.code, body)
                }
                json.decodeFromBody<HealthResponse>(body)
            }
        }
    }

    /** `GET /v1/metadata` — no authentication. */
    suspend fun metadata(uri: String): Result<SignedMetadataEnvelope> =
        execute(uri, "/v1/metadata") { body ->
            json.decodeFromBody<SignedMetadataEnvelope>(body)
        }

    /**
     * `POST /v1/sessions` — opens a WireGuard session.
     *
     * @param credentialType "channel" for on-chain channels or "voucher".
     * @param channel the channel PDA when credentialType is "channel".
     * @param peerPublicKeyBase64 the client's WireGuard public key.
     * @param terms pricing basis; sent when spending a voucher-mode channel.
     * @param openingVoucher opening voucher; must accompany [terms].
     */
    suspend fun openSession(
        uri: String,
        credentialType: String,
        channel: Pubkey?,
        peerPublicKeyBase64: String,
        signer: Ed25519KeyPair,
        terms: Pair<String, ULong>? = null,
        openingVoucher: SignedVoucher? = null,
    ): Result<OpenSessionResponse> {
        val requestBody = OpenSessionRequestBody(
            credential = CredentialBody(type = credentialType, channel = channel?.toBase58()),
            peer = PeerRequestBody(
                type = "wireguard",
                payload = buildJsonObject {
                    put("public_key", peerPublicKeyBase64)
                },
            ),
            terms = terms?.let { SessionTermsBody(basis = it.first, price = it.second) },
            voucher = openingVoucher?.let {
                VoucherBody(
                    cumulative = it.cumulative,
                    signature = Base64.getEncoder().encodeToString(it.signature),
                )
            },
        )
        val bodyBytes = json.encodeToString(
            OpenSessionRequestBody.serializer(),
            requestBody,
        ).toByteArray()
        return execute(uri, "/v1/sessions", method = "POST", body = bodyBytes, signer = signer) {
            json.decodeFromBody<OpenSessionResponse>(it)
        }
    }

    /** `GET /v1/sessions/{id}` — current session status. */
    suspend fun getSession(
        uri: String,
        sessionId: String,
        signer: Ed25519KeyPair,
    ): Result<SessionStatusResponse> =
        execute(uri, "/v1/sessions/$sessionId", method = "GET", signer = signer) {
            json.decodeFromBody<SessionStatusResponse>(it)
        }

    /** `DELETE /v1/sessions/{id}` — closes a session. */
    suspend fun closeSession(
        uri: String,
        sessionId: String,
        signer: Ed25519KeyPair,
    ): Result<Unit> =
        execute(uri, "/v1/sessions/$sessionId", method = "DELETE", signer = signer) { }

    /**
     * `POST /v1/channels/{channel}/vouchers` — submits a signed voucher that
     * attests the cumulative consumed base units. Returns the node's
     * post-redemption `Position` so the caller can audit the ledger.
     */
    suspend fun postVoucher(
        uri: String,
        channel: Pubkey,
        voucher: SignedVoucher,
        signer: Ed25519KeyPair,
    ): Result<PositionInfo> {
        val requestBody = VoucherRequestBody(
            voucher = VoucherBody(
                cumulative = voucher.cumulative,
                signature = Base64.getEncoder().encodeToString(voucher.signature),
            ),
        )
        val bodyBytes = json.encodeToString(
            VoucherRequestBody.serializer(),
            requestBody,
        ).toByteArray()
        return execute(
            uri,
            "/v1/channels/${channel.toBase58()}/vouchers",
            method = "POST",
            body = bodyBytes,
            signer = signer,
        ) {
            json.decodeFromBody<PositionInfo>(it)
        }
    }

    /** `GET /v1/channels/{channel}` — the node's Position view of a channel. */
    suspend fun getChannelPosition(
        uri: String,
        channel: Pubkey,
        signer: Ed25519KeyPair,
    ): Result<PositionInfo> =
        execute(uri, "/v1/channels/${channel.toBase58()}", method = "GET", signer = signer) {
            json.decodeFromBody<PositionInfo>(it)
        }

    /** `GET /v1/channels/{channel}` — raw ledger view of a channel. */
    suspend fun getChannel(
        uri: String,
        channel: Pubkey,
        signer: Ed25519KeyPair,
    ): Result<JsonObject> =
        execute(uri, "/v1/channels/${channel.toBase58()}", method = "GET", signer = signer) {
            json.parseToJsonElement(it).jsonObject
        }

    /**
     * `GET /v1/sessions/{id}/events` — Server-Sent Events stream for a
     * session, read for at most [timeoutMs] milliseconds.
     *
     * Returns the parsed `(eventName, dataJson)` frames collected until the
     * stream closed (a "closed" event or EOF) or the timeout elapsed.
     */
    suspend fun pollEvents(
        uri: String,
        sessionId: String,
        signer: Ed25519KeyPair,
        timeoutMs: Long = 3000,
    ): Result<List<Pair<String, String>>> = withContext(Dispatchers.IO) {
        runCatching<List<Pair<String, String>>> {
            val path = "/v1/sessions/$sessionId/events"
            val url = uri.trimEnd('/') + path
            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/event-stream")
                .apply {
                    SentinelAuth.signedHeaders(signer, "GET", path, ByteArray(0))
                        .forEach { (name, value) -> header(name, value) }
                }
                .build()
            val client = clientFor(uri).newBuilder()
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw parseErrorResponse(response.code, response.body?.string().orEmpty())
                }
                val events = mutableListOf<Pair<String, String>>()
                val deadline = System.currentTimeMillis() + timeoutMs
                val source = response.body?.source() ?: return@use emptyList<Pair<String, String>>()
                while (!source.exhausted() && System.currentTimeMillis() < deadline) {
                    val frame = buildString {
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            if (line.isEmpty()) break
                            appendLine(line)
                        }
                    }
                    var eventName: String? = null
                    var data: String? = null
                    frame.lineSequence()
                        .filter { it.isNotEmpty() }
                        .forEach { line ->
                            when {
                                line.startsWith("event:") ->
                                    eventName = line.removePrefix("event:").trim()

                                line.startsWith("data:") ->
                                    data = line.removePrefix("data:").trim()
                            }
                        }
                    if (eventName != null && data != null) {
                        events.add(eventName!! to data!!)
                        if (eventName == "closed") break
                    }
                }
                events
            }
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private suspend fun <T> execute(
        uri: String,
        path: String,
        method: String = "GET",
        body: ByteArray? = null,
        signer: Ed25519KeyPair? = null,
        parse: (String) -> T,
    ): Result<T> = withContext(Dispatchers.IO) {
        runCatching {
            val url = uri.trimEnd('/') + path
            val request = Request.Builder()
                .url(url)
                .apply {
                    signer?.let { s ->
                        SentinelAuth.signedHeaders(
                            keyPair = s,
                            method = method,
                            pathAndQuery = path,
                            body = body ?: ByteArray(0),
                        ).forEach { (name, value) -> header(name, value) }
                    }
                }
                .method(
                    method,
                    when {
                        body != null -> body.toRequestBody(jsonMediaType)
                        method == "POST" || method == "PUT" || method == "DELETE" ->
                            ByteArray(0).toRequestBody(jsonMediaType)

                        else -> null
                    },
                )
                .build()
            clientFor(uri).newCall(request).execute().use { response ->
                val responseBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw parseErrorResponse(response.code, responseBody)
                }
                parse(responseBody)
            }
        }
    }

    private fun parseErrorResponse(httpStatus: Int, body: String): SentinelApiException {
        val parsed = runCatching { json.parseToJsonElement(body).jsonObject }
        val errorObject = parsed.getOrNull()?.get("error") as? JsonObject
        val code = (errorObject?.get("code") as? JsonPrimitive)?.content
        val message = (
            errorObject?.get("message") as? JsonPrimitive
            )?.content ?: "HTTP $httpStatus"
        return SentinelApiException(httpStatus, code, message)
    }

    private inline fun <reified T> Json.decodeFromBody(body: String): T =
        decodeFromString(body)

    private class AcceptAllTrustManager : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
