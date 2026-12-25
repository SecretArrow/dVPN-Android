package network.sentinel.dvpn.core.solana.rpc

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import network.sentinel.dvpn.core.solana.model.Pubkey
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Base64

/**
 * MockWebServer-driven tests for the RPC transport's rate-limit behaviour.
 *
 * The public Devnet endpoint frequently answers 429 — as an HTTP status AND
 * as a JSON-RPC error object — and the client used to give up after three
 * linear 500ms retries, which surfaced in the app as "DVPN balance never
 * loads". These tests pin the exponential-backoff retry contract.
 */
class SolanaRpcClientRetryTest {

    private lateinit var server: MockWebServer
    private lateinit var client: SolanaRpcClient

    private val owner = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = SolanaRpcClient(
            endpoint = server.url("/").toString(),
            client = OkHttpClient(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `recovers from transient http 429`() = runTest {
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(429).setBody("rate limited"))
        }
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":123},"id":1}""",
            ),
        )

        assertThat(client.getBalance(owner)).isEqualTo(123uL)
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun `recovers from json-rpc level 429`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","error":{"code":429,"message":"Too many requests"},"id":1}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":7},"id":2}""",
            ),
        )

        assertThat(client.getBalance(owner)).isEqualTo(7uL)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `recovers from json-rpc -32005 node behind`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","error":{"code":-32005,"message":"Node is behind"},"id":1}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":9},"id":2}""",
            ),
        )

        assertThat(client.getBalance(owner)).isEqualTo(9uL)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `non-retryable json-rpc error surfaces immediately`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","error":{"code":-32002,"message":"nope"},"id":1}""",
            ),
        )

        val error = runCatching { client.getBalance(owner) }.exceptionOrNull()
        assertThat(error).isInstanceOf(SolanaRpcException::class.java)
        assertThat((error as SolanaRpcException).code).isEqualTo(-32002)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `token account balance parses amount string`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":""" +
                    """{"amount":"2500000","decimals":6,"uiAmountString":"2.5"}},"id":1}""",
            ),
        )

        // 2_500_000 base units at the Devnet mint's 6 decimals = 2.5 DVPN.
        assertThat(client.getTokenAccountBalance(owner)).isEqualTo(2_500_000uL)
    }

    @Test
    fun `mint decimals decoded from raw account data`() = runTest {
        // SPL / Token-2022 mint layout: COption authority (36) + supply u64,
        // u8 decimals at offset 44.
        val data = ByteArray(82)
        // supply 1e15 little-endian:
        var supply = 1_000_000_000_000_000L
        for (i in 0 until 8) {
            data[i] = (supply and 0xFF).toByte()
            supply = supply shr 8
        }
        data[44] = 6 // decimals
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":{""" +
                    """"data":["${Base64.getEncoder().encodeToString(data)}","base64"],""" +
                    """"owner":"TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"}},"id":1}""",
            ),
        )

        assertThat(client.getMintDecimals(owner)).isEqualTo(6)
    }

    @Test
    fun `get token accounts by owner parses jsonParsed amounts`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"jsonrpc":"2.0","result":{"context":{"slot":1},"value":[
                  {"pubkey":"Dmk9bpHKfFcbVYd6WCwpvQbwSRq7u1YMV1dgfVJRfcWk",
                   "account":{"data":{"parsed":{"info":{
                     "mint":"Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa",
                     "owner":"12CJeeJKfzn852K83S2ZabJLUfAGYjWskD1eEZEUKPyD",
                     "tokenAmount":{"amount":"695000000","decimals":6,
                                    "uiAmountString":"695.0"}}}}}}},
                  {"pubkey":"4Xx6Yq71wSpacVkUKDcY7Lg5gPkK7YEX17MhFyEtJv3r",
                   "account":{"data":{"parsed":{"info":{
                     "tokenAmount":{"amount":"1","decimals":6}}}}}}}
                ]},"id":1}
                """.trimIndent().replace("}}}}}}}", "}}}}}}"),
            ),
        )

        val accounts = client.getTokenAccountsByOwner(
            owner = owner,
            mint = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
            tokenProgram = Pubkey.fromString("TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"),
        )
        assertThat(accounts).hasSize(2)
        assertThat(accounts[0].second).isEqualTo(695_000_000uL)
        assertThat(accounts[1].second).isEqualTo(1uL)
        // Total across accounts — what the wallet screen displays.
        assertThat(accounts.sumOf { it.second }).isEqualTo(695_000_001uL)
    }

    @Test
    fun `get token accounts by owner with no accounts returns empty`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","result":{"context":{"slot":1},"value":[]},"id":1}""",
            ),
        )
        val accounts = client.getTokenAccountsByOwner(
            owner = owner,
            mint = Pubkey.fromString("Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"),
            tokenProgram = Pubkey.fromString("TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"),
        )
        assertThat(accounts).isEmpty()
    }
}
