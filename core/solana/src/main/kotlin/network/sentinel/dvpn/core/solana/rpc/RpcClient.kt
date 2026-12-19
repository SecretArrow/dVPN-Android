package network.sentinel.dvpn.core.solana.rpc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import network.sentinel.dvpn.core.solana.model.Pubkey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Minimal Solana JSON-RPC 2.0 client over OkHttp.
 *
 * All public methods are suspending and return domain types. HTTP 429 replies
 * are retried up to three times with linear backoff plus jitter. A JSON-RPC
 * level `error` object is surfaced as [SolanaRpcException].
 *
 * @param endpoint RPC URL, for example `https://api.devnet.solana.com`.
 * @param client OkHttp client used for every request; supply a shared client
 * with connection pooling for production use.
 */
class SolanaRpcClient(
    private val endpoint: String,
    private val client: OkHttpClient,
) {

    private val json = Json { ignoreUnknownKeys = true }
    private val requestId = AtomicLong(0)
    private val jsonMediaType = "application/json".toMediaType()

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Fetches the latest blockhash.
     *
     * @return `(blockhashBase58, lastValidBlockHeight)`.
     */
    suspend fun getLatestBlockhash(): Pair<String, Long> {
        val response = rpcCall(
            "getLatestBlockhash",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("commitment", "confirmed")
                    }
                )
            },
        )
        val value = response.obj("result").obj("value")
        return Pair(value.str("blockhash"), value.getLong("lastValidBlockHeight"))
    }

    /** Returns the lamports balance of [pubkey]. */
    suspend fun getBalance(pubkey: Pubkey): ULong {
        val response = rpcCall(
            "getBalance",
            buildJsonArray {
                add(pubkey.toBase58().asJson())
                add(commitmentObject())
            },
        )
        return response.obj("result").getLong("value").toULong()
    }

    /**
     * Fetches account info. Returns `(data, owner)` where data is
     * Base64-decoded account bytes, or `null` when the account does not exist.
     */
    suspend fun getAccountInfo(pubkey: Pubkey): Pair<ByteArray?, Pubkey>? {
        val response = rpcCall(
            "getAccountInfo",
            buildJsonArray {
                add(pubkey.toBase58().asJson())
                add(
                    buildJsonObject {
                        put("encoding", "base64")
                    }
                )
            },
        )
        val value = response.obj("result").objOrNull("value") ?: return null
        val dataElement = value["data"] as JsonArray
        val data = Base64.getDecoder().decode(dataElement[0].jsonPrimitive.content)
        return Pair(data, Pubkey.fromString(value.str("owner")))
    }

    /**
     * Fetches all accounts owned by [programId], optionally filtered by exact
     * data size. Returns `(pubkey, decodedData)` pairs.
     */
    suspend fun getProgramAccounts(
        programId: Pubkey,
        dataSize: Long? = null,
    ): List<Pair<Pubkey, ByteArray>> {
        val response = rpcCall(
            "getProgramAccounts",
            buildJsonArray {
                add(programId.toBase58().asJson())
                add(
                    buildJsonObject {
                        put("encoding", "base64")
                        if (dataSize != null) {
                            put(
                                "filters",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("dataSize", dataSize)
                                        }
                                    )
                                },
                            )
                        }
                    }
                )
            },
        )
        return response.array("result").map { entry ->
            val obj = entry.jsonObject
            val pubkey = Pubkey.fromString(obj.str("pubkey"))
            val dataElement = (obj["account"] as? JsonObject)?.get("data") as? JsonArray
            val data = Base64.getDecoder()
                .decode(dataElement?.get(0)?.jsonPrimitive?.content ?: "")
            Pair(pubkey, data)
        }
    }

    /**
     * Submits a fully signed and serialized transaction (legacy wire format).
     *
     * @return the Base58 transaction signature.
     */
    suspend fun sendTransaction(txBytes: ByteArray): String {
        val response = rpcCall(
            "sendTransaction",
            buildJsonArray {
                add(Base64.getEncoder().encodeToString(txBytes).asJson())
                add(
                    buildJsonObject {
                        put("encoding", "base64")
                    }
                )
            },
        )
        return (response["result"] as JsonPrimitive).content
    }

    /**
     * Fetches the confirmation status of a transaction signature.
     *
     * @return `(confirmationStatus, slot)` or `null` when not yet known.
     */
    suspend fun getSignatureStatuses(sig: String): Pair<String?, Long>? {
        val response = rpcCall(
            "getSignatureStatuses",
            buildJsonArray {
                add(buildJsonArray { add(sig.asJson()) })
            },
        )
        val first = ((response["result"] as? JsonObject)
            ?.get("value") as? JsonArray)
            ?.firstOrNull()
            ?: return null
        if (first !is JsonObject) return null
        val status = first.strOrNull("confirmationStatus")
        val slot = first.getLongOrNull("slot")
        return if (status == null && slot == null) null else Pair(status, slot ?: 0L)
    }

    /** Returns the current slot for the "confirmed" commitment level. */
    suspend fun getSlot(): Long {
        val response = rpcCall(
            "getSlot",
            buildJsonArray { add(commitmentObject()) },
        )
        return (response["result"] as JsonPrimitive).longOrNull
            ?: throw IllegalStateException("missing result in getSlot response")
    }

    /**
     * Fetches multiple accounts in one round-trip. Each element mirrors
     * [getAccountInfo]: `(data, owner)` or `null` for missing accounts.
     */
    suspend fun getMultipleAccounts(pubkeys: List<Pubkey>): List<Pair<ByteArray?, Pubkey>?> {
        val response = rpcCall(
            "getMultipleAccounts",
            buildJsonArray {
                add(buildJsonArray { pubkeys.forEach { add(it.toBase58().asJson()) } })
                add(
                    buildJsonObject {
                        put("encoding", "base64")
                    }
                )
            },
        )
        return response.obj("result").array("value").map { element ->
            when (element) {
                is JsonObject -> {
                    val dataElement = element["data"] as? JsonArray
                    val data = Base64.getDecoder()
                        .decode(dataElement?.get(0)?.jsonPrimitive?.content ?: "")
                    Pair(data, Pubkey.fromString(element.str("owner")))
                }
                else -> null // JsonNull -> account does not exist
            }
        }
    }

    /**
     * Returns the raw on-chain amount (unscaled base units) of an SPL token
     * account.
     */
    suspend fun getTokenAccountBalance(tokenAccount: Pubkey): ULong {
        val response = rpcCall(
            "getTokenAccountBalance",
            buildJsonArray { add(tokenAccount.toBase58().asJson()) },
        )
        return response.obj("result").obj("value").str("amount").toULong()
    }

    // ------------------------------------------------------------------
    // Transport
    // ------------------------------------------------------------------

    /**
     * Performs one JSON-RPC call, retrying on HTTP 429 (rate limited) up to
     * three times with linear backoff plus jitter.
     *
     * @throws SolanaRpcException when the response carries a JSON-RPC error.
     * @throws IOException on network failures or non-retryable HTTP errors.
     */
    suspend fun rpcCall(method: String, params: JsonElement? = null): JsonObject =
        withContext(Dispatchers.IO) {
            var attempt = 0
            while (true) {
                val body = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", requestId.incrementAndGet())
                    put("method", method)
                    if (params != null) put("params", params)
                }
                val request = Request.Builder()
                    .url(endpoint)
                    .post(body.toString().toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                val responseBody = response.body?.string().orEmpty()
                if (response.code == 429 && attempt < MAX_RETRIES) {
                    response.close()
                    attempt++
                    delay(RATE_LIMIT_BASE_DELAY_MS * attempt + Random.nextLong(250))
                    continue
                }
                try {
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}: $responseBody")
                    }
                    val parsed = json.parseToJsonElement(responseBody).jsonObject
                    val error = parsed.objOrNull("error")
                    if (error != null) {
                        throw SolanaRpcException(
                            error.getLongOrNull("code")?.toInt() ?: -1,
                            error.strOrNull("message") ?: "unknown error",
                        )
                    }
                    return@withContext parsed
                } finally {
                    response.close()
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException("unreachable")
        }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun commitmentObject(): JsonObject = buildJsonObject {
        put("commitment", "confirmed")
    }

    private fun String.asJson(): JsonElement = JsonPrimitive(this)

    private fun JsonObject.obj(key: String): JsonObject =
        requireNotNull(this[key] as? JsonObject) { "missing object '$key' in $this" }

    private fun JsonObject.objOrNull(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.array(key: String): JsonArray =
        requireNotNull(this[key] as? JsonArray) { "missing array '$key' in $this" }

    private fun JsonObject.str(key: String): String =
        requireNotNull((this[key] as? JsonPrimitive)?.content) { "missing string '$key' in $this" }

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content

    private fun JsonObject.getLong(key: String): Long =
        requireNotNull((this[key] as? JsonPrimitive)?.longOrNull) { "missing number '$key' in $this" }

    private fun JsonObject.getLongOrNull(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonElement.str(): String =
        requireNotNull((this as? JsonPrimitive)?.content) { "expected string, got $this" }

    private companion object {
        const val MAX_RETRIES = 3
        const val RATE_LIMIT_BASE_DELAY_MS = 500L
    }
}
