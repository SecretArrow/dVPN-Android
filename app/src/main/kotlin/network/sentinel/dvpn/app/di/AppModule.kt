package network.sentinel.dvpn.app.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import network.sentinel.dvpn.core.sentinel.discovery.NodeDiscovery
import network.sentinel.dvpn.core.sentinel.environment.Environments
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.nodeapi.NodeApiClient
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Qualifier for the app-wide shared [OkHttpClient] used by generic HTTP
 * callers (connectivity probes, downloads). The Solana RPC client gets its own
 * instance with RPC-appropriate timeouts, and [NodeApiClient] manages its own
 * per-host trust-all clients internally.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SharedHttpClient

/**
 * App-level Hilt bindings.
 *
 * `:core` classes are deliberately constructor-light: [SentinelProgramClient],
 * [NodeApiClient] and [NodeDiscovery] are plain classes without
 * `@Singleton @Inject constructor`, so this module is the single place that
 * decides their lifetimes:
 *
 *  - [SentinelEnvironment] — the active network (Devnet-only today, see
 *    `Environments` KDoc).
 *  - [SolanaRpcClient] — one instance sharing a pooled OkHttp client.
 *  - [SentinelProgramClient] — singleton over the RPC client.
 *  - [NodeApiClient] — singleton; internally caches one OkHttp client per
 *    node host (self-signed TLS on node APIs), see its KDoc.
 *  - [NodeDiscovery] — singleton combining on-chain listing + health probes.
 *  - [OkHttpClient] ([SharedHttpClient]) — unscoped provider so callers can
 *    `newBuilder()` from a shared, connection-pooled base.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /** The Sentinel network this build talks to (Devnet until Mainnet ships). */
    @Provides
    @Singleton
    fun sentinelEnvironment(): SentinelEnvironment = Environments.DEVNET

    /** JSON-RPC client for the Solana cluster of [environment]. */
    @Provides
    @Singleton
    fun solanaRpcClient(environment: SentinelEnvironment): SolanaRpcClient =
        SolanaRpcClient(
            endpoint = environment.rpcUrl,
            client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build(),
        )

    /** REST client for Sentinel node APIs (`/v1/health`, `/v1/sessions`, ...). */
    @Provides
    @Singleton
    fun nodeApiClient(): NodeApiClient = NodeApiClient()

    /** On-chain channel/payment client for the Sentinel dVPN program. */
    @Provides
    @Singleton
    fun sentinelProgramClient(rpc: SolanaRpcClient): SentinelProgramClient =
        SentinelProgramClient(rpc)

    /** Node discovery: on-chain listing filtered by health probes. */
    @Provides
    @Singleton
    fun nodeDiscovery(
        program: SentinelProgramClient,
        api: NodeApiClient,
    ): NodeDiscovery = NodeDiscovery(program, api)

    /**
     * Shared, connection-pooled HTTP client for app-layer callers. Returned
     * unscoped: each consumer derives its own copy via `newBuilder()` so
     * per-call timeouts never leak between features, while all copies share
     * the same pool and dispatcher.
     */
    @Provides
    @SharedHttpClient
    fun okHttpClient(@ApplicationContext context: Context): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
}
