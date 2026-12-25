package network.sentinel.dvpn.app.session

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import network.sentinel.dvpn.app.notifications.NotificationCenter
import network.sentinel.dvpn.app.settings.AppSettingsStore
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import network.sentinel.dvpn.core.sentinel.economics.PayerMath
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.ChannelInfo
import network.sentinel.dvpn.core.sentinel.model.LedgerInfo
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.model.PositionInfo
import network.sentinel.dvpn.core.sentinel.model.UsageInfo
import network.sentinel.dvpn.core.sentinel.nodeapi.MetadataVerifier
import network.sentinel.dvpn.core.sentinel.nodeapi.NodeApiClient
import network.sentinel.dvpn.core.sentinel.nodeapi.SentinelApiException
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.sentinel.voucher.SignedVoucher
import network.sentinel.dvpn.core.sentinel.voucher.VoucherSigner
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.vpn.ActiveSessionStore
import network.sentinel.dvpn.core.vpn.PersistedSession
import network.sentinel.dvpn.core.vpn.TunnelState
import network.sentinel.dvpn.core.vpn.VpnTunnel
import network.sentinel.dvpn.core.vpn.WgTunnelConfig
import network.sentinel.dvpn.core.wallet.WalletLockState
import network.sentinel.dvpn.core.wallet.WalletManager
import network.sentinel.dvpn.app.settings.DEFAULT_DNS_SERVERS
import com.wireguard.crypto.KeyPair as WgKeyPair
import java.net.URI
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Owns the full lifecycle of a metered dVPN session: on-chain channel
 * opening, node REST session, WireGuard tunnel, voucher settlement, escrow
 * top-ups, auto-reconnect and teardown.
 *
 * ## Connect flow (happy path)
 *
 * ```
 * connect(node)
 *   ├─ (0) wallet unlocked + txSigner available (else fail "Wallet is locked")
 *   ├─ (1) fresh X25519 WireGuard keypair (com.wireguard.crypto.KeyPair)
 *   ├─ (2) openChannel on-chain  ── escrow = settings.escrowDepositBaseUnits
 *   ├─ (3) nodeApi.openSession   ── credential "channel", WG public key
 *   ├─ (4) VpnTunnel.start       ── WG config from node payload
 *   ├─ (5) verifyTunnelConnectivity + egressIp
 *   └─ (6) Connected: persist session, notify, start keepalive loop
 * ```
 *
 * ## Escrow economics
 *
 * All amounts are on-chain base units of the DVPN token. The Devnet mint is
 * a Token-2022 mint with **6 decimals**: 1 DVPN = 1_000_000 base units. The
 * default escrow of [ESCROW_DEFAULT_BASE_UNITS] = 200_000 base units is
 * 0.2 DVPN. The keepalive loop compares the node-reported cumulative
 * consumption against the ledger escrow and, once
 * `consumed + ESCROW_MARGIN_BASE_UNITS` exceeds the escrow, posts a voucher
 * for the consumed amount (so the node can redeem on-chain) and then tops
 * the channel up by [TOPUP_BASE_UNITS]. Vouchers are also posted every
 * [VOUCHER_EVERY_N_LOOPS] loop ticks as the settlement cadence, so the node
 * can redeem periodically instead of only at close.
 *
 * ## Reconnect ladder
 *
 * Tunnel death (state CONNECTED → ERROR/DISCONNECTED while the session is
 * live) triggers: up to [MAX_RECONNECT_ATTEMPTS] attempts with backoffs
 * [RECONNECT_BACKOFF_MS]; each attempt first tries an in-place WireGuard
 * restart with the still-held config, and if that fails a full session
 * re-open on the SAME channel (the channel and its escrow stay valid; no new
 * on-chain transaction) with a fresh WireGuard keypair. On exhaustion the
 * user is alerted and the state becomes [SessionEvent.Failed].
 *
 * ## Process death / reattach
 *
 * The WireGuard private key is memory-only by design (never persisted), and
 * the node pins the peer public key at session open, so a dead process cannot
 * resume the same node session. [reattachAfterProcessDeath] therefore closes
 * the stale node session best-effort and opens a NEW session on the same
 * still-escrowed channel with a fresh keypair. See
 * `docs/agents/08-orchestrator.md` for the full design note.
 */
@Singleton
class SessionOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vpnTunnel: VpnTunnel,
    private val programClient: SentinelProgramClient,
    private val nodeApi: NodeApiClient,
    private val walletManager: WalletManager,
    private val sessionStore: ActiveSessionStore,
    private val notificationCenter: NotificationCenter,
    private val appSettings: AppSettingsStore,
    private val environment: SentinelEnvironment,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _sessionState = MutableStateFlow(ActiveSessionState())
    val sessionState: StateFlow<ActiveSessionState> = _sessionState.asStateFlow()

    private val _events = MutableSharedFlow<SessionEvent>(
        replay = 0,
        extraBufferCapacity = 16,
    )
    val events: SharedFlow<SessionEvent> = _events.asSharedFlow()

    /** Live session context shared between connect, keepalive and reconnect. */
    private data class LiveSession(
        val node: NodeInfo,
        val sessionId: String,
        val channelPda: Pubkey,
        val channelOpenedAt: Long,
        val sessionKeyPair: Ed25519KeyPair,
        /** Pricing terms agreed at open (basis from the node price fields). */
        val basis: PayerMath.Basis = PayerMath.Basis.PER_GB,
        val price: ULong = 0u,
    )

    private var live: LiveSession? = null
    private var keepaliveJob: Job? = null
    private var reconnectJob: Job? = null

    /**
     * The in-flight connect coroutine, set by the owner of the connect
     * scope. Lets [disconnect] cancel a running connect (previously a
     * disconnect mid-connect left the connect finishing in the background
     * and re-publishing Connected + billing against the user's wish) and
     * lets [connect] itself guard against parallel connects.
     */
    @Volatile
    var connectJob: Job? = null
    private var lastVoucherCumulative: ULong = 0u
    private var keepaliveLoopCount: Long = 0

    init {
        observeTunnelState()
    }

    // ------------------------------------------------------------------
    // Connect
    // ------------------------------------------------------------------

    /**
     * Runs the full connect flow against [node].
     *
     * Escrow: [network.sentinel.dvpn.app.settings.AppSettings.escrowDepositBaseUnits]
     * base units (6-decimal DVPN; default 0.2 DVPN) are locked in the new
     * channel. If any step fails after the channel was opened, the channel is
     * left OPEN (escrow intact, no on-chain close is attempted blindly) and
     * the failure is surfaced to the UI, which offers an explicit
     * "close channel" action — see the class KDoc.
     *
     * @return success once CONNECTED (verified egress), or failure whose
     *   message is safe to show to the user.
     */
    suspend fun connect(node: NodeInfo): Result<Unit> {
        if (_sessionState.value.event is SessionEvent.Connected) {
            return fail("Already connected to ${_sessionState.value.node?.country ?: "a node"} — disconnect first")
        }
        if (connectJob?.isActive == true || _sessionState.value.isBusy) {
            // A connect is ALREADY running: do NOT overwrite its Connecting*
            // event with Failed — that used to hide the live progress card,
            // re-enable the buttons and let a third tap open a SECOND
            // channel (double escrow lock). Report without touching state.
            return Result.failure(
                IllegalStateException(
                    "A connection attempt is already in progress — watch the Dashboard for its live status",
                ),
            )
        }

        // (0) Wallet must be unlocked and able to sign the on-chain tx.
        val txSigner = walletManager.txSigner()
        if (walletManager.lockState.value != WalletLockState.UNLOCKED || txSigner == null) {
            return fail("Wallet is locked")
        }
        val signer = txSigner

        // Everything below can throw (RPC IOException, DataStore failures,
        // URI syntax, JSON decode of the peer payload) — previously any of
        // those crashed the app AND left the state machine stuck on a busy
        // Connecting event, permanently disabling Connect. The catch block
        // tears down whatever half-open resources were created and always
        // emits a Failed event.
        var nodeSession: Pair<String, Ed25519KeyPair>? = null
        var nodeUri: String? = null
        var tunnelStarted = false
        val startedConnect = connectJob
        try {
            // (1) Fresh WireGuard X25519 keypair for this session only. The
            // private key never leaves memory (held by VpnTunnel's config).
            setEvent(SessionEvent.ConnectingToNode, node)
            val wgKeyPair = WgKeyPair()
            val wgPublicKeyBase64 = wgKeyPair.publicKey.toBase64()

            // (1b) Verify the node's signed metadata before paying anything:
            // signature under the node-metadata domain, claims (node/owner/
            // program_id/operator), time window and price cross-check against
            // the on-chain node account (protocol §2). A node that fails here
            // never sees a channel or a voucher.
            val metadata = runCatching {
                nodeApi.metadata(node.uri).getOrThrow()
            }.getOrNull()
            if (metadata != null) {
                MetadataVerifier.verify(metadata, node, environment.programId)
                    .onFailure { error ->
                        return fail("Node metadata verification failed: ${error.message}")
                    }
            }
            // A node that serves NO metadata at all is treated as unverified but
            // still usable on devnet (health probing already filtered dead
            // nodes); production hardening would refuse here.

            // (2) Open the on-chain payment channel with escrow.
            setEvent(SessionEvent.OpeningChannel, node)
            val settings = appSettings.current()
            val channelId = ByteArray(CHANNEL_ID_BYTES).also { SecureRandom().nextBytes(it) }
            val escrow = settings.escrowDepositBaseUnits
            val sessionKeys = walletManager.ensureSessionKeys().getOrElse { error ->
                return fail("Could not access session keys: ${error.message}")
            }
            val sessionKeyPair = Ed25519KeyPair(sessionKeys.first)
            val channelPda = programClient.openChannel(
                env = environment,
                signer = signer,
                nodePda = node.pda,
                channelId = channelId,
                escrowBaseUnits = escrow,
                voucherSignerPubkey = sessionKeyPair.publicKey,
            ).getOrElse { error ->
                return fail("Opening channel failed: ${error.message}")
            }

            // (2b) Pricing terms: pay per GB at the node's on-chain per-GB
            // price. The opening voucher pre-pays one block so the node
            // accepts the session immediately (protocol §3.3). The voucher
            // signs the channel's on-chain openedAt — a wall-clock fallback
            // here used to invalidate EVERY voucher signature (node rejects
            // with invalid_voucher_signature), so the real on-chain value is
            // now mandatory: retry, then fail.
            val channelAccount = retryFetchChannel(channelPda)
                ?: return fail(
                    "Channel was created on-chain but its account could not be read back " +
                        "— tap Connect again to use the wallet screen's close-channel action",
                )
            val channelOpenedAt = channelAccount.openedAt
            val basis = PayerMath.Basis.PER_GB
            val price = node.channelPricePerGb
            // Clamp the prepay block to at most half the escrow: with
            // high-priced nodes the unclamped block swallowed the ENTIRE
            // escrow in the opening voucher, after which no top-up could
            // ever run (cumulative == escrow) and the session died on first
            // settlement with escrow-low notification spam.
            val rawBlock = PayerMath.prepayBlock(basis, price, PREPAY_BLOCK_BYTES)
            val blockOwed = if (escrow > 1uL) minOf(rawBlock, escrow / 2uL) else rawBlock
            val openingCumulative = PayerMath.nextCumulative(
                escrow = escrow,
                paid = 0u,
                owed = 0u,
                blockOwed = blockOwed,
            )
            val openingVoucher = if (price > 0uL && openingCumulative > 0uL) {
                VoucherSigner.signChannelVoucher(
                    keyPair = sessionKeyPair,
                    channelPda = channelPda,
                    openedAt = channelOpenedAt,
                    cumulative = openingCumulative,
                )
            } else {
                null
            }

            // (3) Open the REST session on the node.
            setEvent(SessionEvent.OpeningSession, node)
            val openResponse = nodeApi.openSession(
                uri = node.uri,
                credentialType = CREDENTIAL_TYPE_CHANNEL,
                channel = channelPda,
                peerPublicKeyBase64 = wgPublicKeyBase64,
                signer = sessionKeyPair,
                terms = if (price > 0uL) basis.wire to price else null,
                openingVoucher = openingVoucher,
            ).getOrElse { error ->
                return fail("Node refused the session: ${friendly(error)}")
            }
            nodeSession = openResponse.sessionId to sessionKeyPair
            nodeUri = node.uri
            val wgPeer = openResponse.wireguardPeer()
                ?: return fail("Node did not return a WireGuard payload")

            // (4) Bring the tunnel up.
            setEvent(SessionEvent.StartingTunnel, node)
            if (!vpnTunnel.isVpnPrepared(context)) {
                return fail("VPN permission not granted")
            }
            if (wgPeer.publicKey.isBlank()) {
                return fail("Node returned an empty WireGuard public key")
            }
            val nodeHost = runCatching { URI(node.uri).host }.getOrNull()
                ?: node.uri.removePrefix("https://").removePrefix("http://").substringBefore('/')
            val config = WgTunnelConfig(
                interfacePrivateKeyBase64 = wgKeyPair.privateKey.toBase64(),
                interfaceAddresses = wgPeer.addresses.ifEmpty { listOf(DEFAULT_INTERFACE_ADDRESS) },
                dnsServers = settings.dnsServers.ifEmpty { DEFAULT_DNS_SERVERS },
                mtu = wgPeer.mtu,
                peerPublicKeyBase64 = wgPeer.publicKey,
                endpointHost = nodeHost,
                endpointPort = wgPeer.port,
            )
            vpnTunnel.start(config).getOrElse { error ->
                // The channel stays OPEN with its escrow; the UI must offer a
                // close-channel action. Close the half-open node session so the
                // node stops billing from its side.
                runCatching {
                    nodeApi.closeSession(node.uri, openResponse.sessionId, sessionKeyPair)
                }
                nodeSession = null
                return fail("Tunnel start failed: ${error.message}")
            }
            tunnelStarted = true

            // (5) Verify real egress through the tunnel. A tunnel that comes
            // UP but never passes traffic (bad endpoint / handshake) used to
            // be reported as Connected — now it fails loudly and cleans up.
            if (!vpnTunnel.verifyTunnelConnectivity()) {
                return fail("Tunnel is up but no traffic flows — the node endpoint is unreachable. Try another node.")
            }
            val egress = vpnTunnel.egressIp()

            // (6) Connected: persist metadata, notify, start the keepalive loop.
            live = LiveSession(
                node = node,
                sessionId = openResponse.sessionId,
                channelPda = channelPda,
                channelOpenedAt = channelOpenedAt,
                sessionKeyPair = sessionKeyPair,
                basis = basis,
                price = price,
            )
            lastVoucherCumulative = maxOf(
                openResponse.ledger?.cumulativeBaseUnits ?: 0u,
                openingCumulative,
            )
            keepaliveLoopCount = 0
            sessionStore.save(
                PersistedSession(
                    nodePda = node.pda.toBase58(),
                    sessionId = openResponse.sessionId,
                    channelPda = channelPda.toBase58(),
                    startedAtMillis = System.currentTimeMillis(),
                    peerPublicKey = wgPeer.publicKey,
                    endpointHost = nodeHost,
                    endpointPort = wgPeer.port,
                    interfaceAddresses = config.interfaceAddresses,
                    mtu = config.mtu,
                ),
            )
            KeepaliveWorker.schedule(context)
            _sessionState.value = _sessionState.value.copy(
                event = SessionEvent.Connected,
                node = node,
                sessionId = openResponse.sessionId,
                channelPda = channelPda,
                consumption = openResponse.consumption,
                ledger = openResponse.ledger,
                startedAtMillis = System.currentTimeMillis(),
                egressIp = egress,
                tunnelState = TunnelState.CONNECTED,
            )
            emit(SessionEvent.Connected)
            notificationCenter.showConnected(node.country)
            startKeepalive()
            return Result.success(Unit)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            // Best-effort cleanup of half-open resources so nothing is left
            // billing in the background, then surface a Failed event.
            if (tunnelStarted) {
                runCatching { vpnTunnel.stop() }
            }
            nodeSession?.let { (sessionId, keyPair) ->
                runCatching { nodeApi.closeSession(nodeUri!!, sessionId, keyPair) }
            }
            return fail("${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Reads the channel account back with a few retries (propagation lag). */
    private suspend fun retryFetchChannel(channelPda: Pubkey): ChannelInfo? {
        repeat(3) { attempt ->
            programClient.fetchChannel(environment, channelPda).getOrNull()?.let { return it }
            kotlinx.coroutines.delay(400L * (attempt + 1))
        }
        return null
    }

    // ------------------------------------------------------------------
    // Disconnect
    // ------------------------------------------------------------------

    /**
     * Tears the session down.
     *
     * Order matters for fair billing: the tunnel stops first (no further
     * usage), then a final voucher attesting the last known cumulative
     * consumption is posted (so the node can redeem exactly what was used),
     * then the REST session is closed, then the on-chain channel enters the
     * delayed close (`startCloseChannel` — the node redeems vouchers on-chain;
     * final `closeChannel` rent reclaim can be done later from the wallet
     * screen). All node/API steps are best-effort: a dead node must not
     * prevent the user from disconnecting locally.
     *
     * @param userInitiated false when the system/keepalive initiated the
     *   teardown (session closed by node); suppresses the "Disconnected"
     *   event notification in favour of the caller's alert.
     */
    suspend fun disconnect(userInitiated: Boolean = true): Result<Unit> {
        val session = live
        // A disconnect while a connect is still in flight used to leave a
        // zombie: the connect finished afterwards, published Connected and
        // restarted billing against the user's explicit wish. Cancel it and
        // wait for it to finish its (fast, cancellable) cleanup.
        connectJob?.cancel()
        runCatching { connectJob?.join() }
        connectJob = null
        keepaliveJob?.cancel()
        keepaliveJob = null
        reconnectJob?.cancel()
        reconnectJob = null

        // Never tear down from INSIDE the keepalive's own coroutine:
        // disconnect() cancels keepaliveJob, and the withContext suspension
        // points below would throw CancellationException mid-teardown,
        // leaving the tunnel up and the persisted session in the store
        // (zombie session). When the keepalive detected the node-side close
        // it now breaks out of its loop and calls disconnect on the parent
        // scope instead.
        _sessionState.value = _sessionState.value.copy(
            event = SessionEvent.Disconnected(null),
        )

        vpnTunnel.stop()

        if (session != null) {
            val signer = walletManager.txSigner()
            // Final voucher so the node settles the exact last consumption.
            if (signer != null) {
                settleFinalVoucher(session, signer)
            }
            runCatching {
                nodeApi.closeSession(session.node.uri, session.sessionId, session.sessionKeyPair)
            }
            if (signer != null) {
                programClient.startCloseChannel(
                    env = environment,
                    signer = signer,
                    channelPda = session.channelPda,
                ).onSuccess {
                    // Finalize the close once the on-chain grace window has
                    // elapsed (protocol §5.3): close_channel returns
                    // `escrow − redeemed` to the wallet's user balance.
                    scheduleFinalClose(session.channelPda)
                }.onFailure {
                    notificationCenter.showPaymentIssue(
                        "Channel close could not be started on-chain. " +
                            "Retry from the wallet screen.",
                    )
                }
            }
        }

        sessionStore.clear()
        KeepaliveWorker.cancel(context)
        sessionKeyPairOf(session)?.zeroize()
        live = null
        lastVoucherCumulative = 0u

        val event = SessionEvent.Disconnected(null)
        _sessionState.value = _sessionState.value.copy(
            event = event,
            tunnelState = TunnelState.DISCONNECTED,
            // Clear ALL per-session data: channelPda/consumption/ledger used
            // to survive a disconnect, so the wallet kept highlighting a
            // channel as "Active session channel" after the session was gone.
            channelPda = null,
            sessionId = null,
            consumption = null,
            ledger = null,
            egressIp = null,
            startedAtMillis = 0L,
            stats = null,
        )
        emit(event)
        if (userInitiated) {
            notificationCenter.showDisconnected()
        }
        return Result.success(Unit)
    }

    // ------------------------------------------------------------------
    // Reattach after process death
    // ------------------------------------------------------------------

    /**
     * Re-establishes a session after the process (and with it the VPN service
     * and all memory-only keys) died while a session was persisted.
     *
     * Design decision (security): the WireGuard private key is deliberately
     * never persisted, and the node pins the peer public key at session open,
     * so the old node session cannot be resumed. Instead this:
     *
     * 1. Re-fetches the node account; if it vanished or was delisted, alert
     *    and clear the persisted session.
     * 2. If the tunnel somehow is still CONNECTED (service survived), just
     *    rebuilds in-memory state from `getSession`.
     * 3. Otherwise closes the stale node session best-effort and opens a NEW
     *    session on the SAME channel (channel + escrow remain valid; no new
     *    on-chain transaction) with a fresh WireGuard keypair.
     * 4. If the node refuses (e.g. channel entered closing state), alerts
     *    "tunnel lost" and clears the store.
     */
    suspend fun reattachAfterProcessDeath(persisted: PersistedSession) {
        if (_sessionState.value.event is SessionEvent.Connected || _sessionState.value.isBusy) {
            return // live orchestrator already owns a session
        }

        val nodePda = runCatching { Pubkey.fromString(persisted.nodePda) }.getOrNull()
        if (nodePda == null) {
            sessionStore.clear()
            notificationCenter.showTunnelLost()
            return
        }
        val node = programClient.fetchNode(environment, nodePda).getOrNull()
        if (node == null || node.status != NodeInfo.STATUS_LISTED) {
            sessionStore.clear()
            notificationCenter.showTunnelLost()
            return
        }

        if (vpnTunnel.state.value == TunnelState.CONNECTED) {
            // Service survived: rebuild in-memory state only.
            val sessionKeys = walletManager.ensureSessionKeys().getOrNull()
            if (sessionKeys != null) {
                val keyPair = Ed25519KeyPair(sessionKeys.first)
                val status = nodeApi.getSession(node.uri, persisted.sessionId, keyPair).getOrNull()
                // openedAt is on-chain SECONDS; startedAtMillis is
                // MILLISECONDS. Mixing them made every voucher signed after
                // a reattach fail signature verification (wrong openedAt by
                // ~1000x). Prefer the on-chain channel account, and only
                // then the node ledger — never wall-clock millis.
                val channelOpenedAt = status?.ledger?.openedAt
                    ?: programClient.fetchChannel(
                        environment,
                        Pubkey.fromString(persisted.channelPda),
                    ).getOrNull()?.openedAt
                    ?: (persisted.startedAtMillis / 1000L)
                live = LiveSession(
                    node = node,
                    sessionId = persisted.sessionId,
                    channelPda = Pubkey.fromString(persisted.channelPda),
                    channelOpenedAt = channelOpenedAt,
                    sessionKeyPair = keyPair,
                )
                lastVoucherCumulative = status?.ledger?.cumulativeBaseUnits ?: 0u
                _sessionState.value = ActiveSessionState(
                    event = SessionEvent.Connected,
                    node = node,
                    sessionId = persisted.sessionId,
                    channelPda = Pubkey.fromString(persisted.channelPda),
                    consumption = status?.consumption,
                    ledger = status?.ledger,
                    startedAtMillis = persisted.startedAtMillis,
                    egressIp = vpnTunnel.egressIp(),
                    tunnelState = TunnelState.CONNECTED,
                    stats = vpnTunnel.stats.value,
                )
                startKeepalive()
            }
            return
        }

        // Full re-open on the same channel.
        _sessionState.value = ActiveSessionState(
            event = SessionEvent.Reconnecting(1),
            node = node,
            channelPda = Pubkey.fromString(persisted.channelPda),
        )
        val sessionKeys = walletManager.ensureSessionKeys().getOrNull()
        if (sessionKeys == null) {
            sessionStore.clear()
            notificationCenter.showTunnelLost()
            return
        }
        val sessionKeyPair = Ed25519KeyPair(sessionKeys.first)

        // The old session is dead from the node's perspective (stale peer
        // key); close it best-effort so it stops counting.
        runCatching {
            nodeApi.closeSession(node.uri, persisted.sessionId, sessionKeyPair)
        }

        val wgKeyPair = WgKeyPair()
        // Terms for the re-opened session mirror the fresh connect: pay per
        // GB at the node's current on-chain price (nodes enforcing terms
        // refuse a session opened without them).
        val reattachPrice = node.channelPricePerGb
        val openResponse = nodeApi.openSession(
            uri = node.uri,
            credentialType = CREDENTIAL_TYPE_CHANNEL,
            channel = Pubkey.fromString(persisted.channelPda),
            peerPublicKeyBase64 = wgKeyPair.publicKey.toBase64(),
            signer = sessionKeyPair,
            terms = if (reattachPrice > 0uL) {
                PayerMath.Basis.PER_GB.wire to reattachPrice
            } else {
                null
            },
        ).getOrNull()
        val wgPeer = openResponse?.wireguardPeer()
        if (openResponse == null || wgPeer == null || wgPeer.publicKey.isBlank()) {
            sessionStore.clear()
            notificationCenter.showTunnelLost()
            return
        }

        val settings = appSettings.current()
        val config = WgTunnelConfig(
            interfacePrivateKeyBase64 = wgKeyPair.privateKey.toBase64(),
            interfaceAddresses = wgPeer.addresses.ifEmpty { listOf(DEFAULT_INTERFACE_ADDRESS) },
            dnsServers = settings.dnsServers.ifEmpty { DEFAULT_DNS_SERVERS },
            mtu = wgPeer.mtu,
            peerPublicKeyBase64 = wgPeer.publicKey,
            endpointHost = persisted.endpointHost,
            endpointPort = persisted.endpointPort,
        )
        val started = vpnTunnel.start(config).isSuccess
        if (!started || !vpnTunnel.verifyTunnelConnectivity()) {
            sessionStore.clear()
            notificationCenter.showTunnelLost()
            return
        }

        val channelPda = Pubkey.fromString(persisted.channelPda)
        // openedAt must be the on-chain SECONDS value (see the reattach note
        // above): node ledger first, then the on-chain channel account, and
        // only then persisted startedAt/1000 — never raw milliseconds.
        val reattachOpenedAt = openResponse.ledger?.openedAt
            ?: programClient.fetchChannel(environment, channelPda).getOrNull()?.openedAt
            ?: (persisted.startedAtMillis / 1000L)
        live = LiveSession(
            node = node,
            sessionId = openResponse.sessionId,
            channelPda = channelPda,
            channelOpenedAt = reattachOpenedAt,
            sessionKeyPair = sessionKeyPair,
            basis = PayerMath.Basis.PER_GB,
            price = reattachPrice,
        )
        lastVoucherCumulative = openResponse.ledger?.cumulativeBaseUnits ?: 0u
        keepaliveLoopCount = 0
        sessionStore.save(
            persisted.copy(
                sessionId = openResponse.sessionId,
                startedAtMillis = System.currentTimeMillis(),
                peerPublicKey = wgPeer.publicKey,
                interfaceAddresses = config.interfaceAddresses,
                mtu = config.mtu,
            ),
        )
        _sessionState.value = ActiveSessionState(
            event = SessionEvent.Connected,
            node = node,
            sessionId = openResponse.sessionId,
            channelPda = channelPda,
            consumption = openResponse.consumption,
            ledger = openResponse.ledger,
            startedAtMillis = System.currentTimeMillis(),
            egressIp = vpnTunnel.egressIp(),
            tunnelState = TunnelState.CONNECTED,
        )
        emit(SessionEvent.Connected)
        notificationCenter.showConnected(node.country)
        startKeepalive()
    }

    // ------------------------------------------------------------------
    // Tunnel-death handling and auto-reconnect
    // ------------------------------------------------------------------

    /**
     * Called from the tunnel-state observer when CONNECTED degraded to
     * ERROR/DISCONNECTED without the orchestrator tearing it down. Drives the
     * reconnect ladder described in the class KDoc.
     */
    internal fun handleTunnelDeath(reason: String) {
        val session = live ?: return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            if (!appSettings.current().autoReconnect) {
                finishReconnectFailed(reason)
                return@launch
            }
            for (attempt in 1..MAX_RECONNECT_ATTEMPTS) {
                setEvent(SessionEvent.Reconnecting(attempt), session.node)
                notificationCenter.showReconnecting(attempt)
                delay(RECONNECT_BACKOFF_MS[minOf(attempt - 1, RECONNECT_BACKOFF_MS.lastIndex)])

                // Fast path: in-place WireGuard restart with the held config.
                val config = vpnTunnel.currentConfig()
                if (config != null && vpnTunnel.restart(config).isSuccess &&
                    vpnTunnel.verifyTunnelConnectivity()
                ) {
                    setEvent(SessionEvent.Connected, session.node)
                    emit(SessionEvent.Connected)
                    return@launch
                }

                // Slow path: re-open the node session on the SAME channel
                // (escrow intact) with a fresh WireGuard keypair.
                if (reopenSessionOnSameChannel(session)) {
                    setEvent(SessionEvent.Connected, session.node)
                    emit(SessionEvent.Connected)
                    return@launch
                }
            }
            finishReconnectFailed(reason)
        }
    }

    /** Re-opens the node session with a fresh keypair on the same channel. */
    private suspend fun reopenSessionOnSameChannel(session: LiveSession): Boolean {
        if (!vpnTunnel.isVpnPrepared(context)) return false
        // Close the (probably half-dead) old session first.
        runCatching {
            nodeApi.closeSession(session.node.uri, session.sessionId, session.sessionKeyPair)
        }
        val wgKeyPair = WgKeyPair()
        val response = nodeApi.openSession(
            uri = session.node.uri,
            credentialType = CREDENTIAL_TYPE_CHANNEL,
            channel = session.channelPda,
            peerPublicKeyBase64 = wgKeyPair.publicKey.toBase64(),
            signer = session.sessionKeyPair,
        ).getOrNull() ?: return false
        val peer = response.wireguardPeer() ?: return false
        if (peer.publicKey.isBlank()) return false
        val settings = appSettings.current()
        val nodeHost = URI(session.node.uri).host
            ?: session.node.uri.removePrefix("https://").removePrefix("http://").substringBefore('/')
        val config = WgTunnelConfig(
            interfacePrivateKeyBase64 = wgKeyPair.privateKey.toBase64(),
            interfaceAddresses = peer.addresses.ifEmpty { listOf(DEFAULT_INTERFACE_ADDRESS) },
            dnsServers = settings.dnsServers.ifEmpty { DEFAULT_DNS_SERVERS },
            mtu = peer.mtu,
            peerPublicKeyBase64 = peer.publicKey,
            endpointHost = nodeHost,
            endpointPort = peer.port,
        )
        if (!vpnTunnel.restart(config).isSuccess) return false
        if (!vpnTunnel.verifyTunnelConnectivity()) return false

        live = session.copy(sessionId = response.sessionId)
        lastVoucherCumulative = response.ledger?.cumulativeBaseUnits ?: lastVoucherCumulative
        sessionStore.save(
            PersistedSession(
                nodePda = session.node.pda.toBase58(),
                sessionId = response.sessionId,
                channelPda = session.channelPda.toBase58(),
                startedAtMillis = System.currentTimeMillis(),
                peerPublicKey = peer.publicKey,
                endpointHost = nodeHost,
                endpointPort = peer.port,
                interfaceAddresses = config.interfaceAddresses,
                mtu = config.mtu,
            ),
        )
        _sessionState.value = _sessionState.value.copy(
            sessionId = response.sessionId,
            consumption = response.consumption,
            ledger = response.ledger,
            egressIp = vpnTunnel.egressIp(),
            tunnelState = TunnelState.CONNECTED,
        )
        return true
    }

    private suspend fun finishReconnectFailed(reason: String) {
        val session = live
        keepaliveJob?.cancel()
        keepaliveJob = null
        session?.let {
            runCatching {
                nodeApi.closeSession(it.node.uri, it.sessionId, it.sessionKeyPair)
            }
        }
        sessionStore.clear()
        live = null
        val event = SessionEvent.Failed(reason.ifBlank { "Tunnel down" })
        _sessionState.value = _sessionState.value.copy(event = event)
        emit(event)
        notificationCenter.showTunnelLost()
    }

    private fun observeTunnelState() {
        scope.launch {
            var previous = vpnTunnel.state.value
            vpnTunnel.state.collect { newState ->
                val wasConnected = previous == TunnelState.CONNECTED
                previous = newState
                _sessionState.value = _sessionState.value.copy(
                    tunnelState = newState,
                    stats = vpnTunnel.stats.value,
                )
                if (wasConnected &&
                    (newState == TunnelState.ERROR || newState == TunnelState.DISCONNECTED) &&
                    live != null &&
                    reconnectJob?.isActive != true &&
                    _sessionState.value.event is SessionEvent.Connected
                ) {
                    handleTunnelDeath(vpnTunnel.lastError.value ?: "tunnel down")
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Keepalive loop
    // ------------------------------------------------------------------

    /**
     * Starts the in-process keepalive loop (runs while the app/FGS process is
     * alive; the WorkManager watchdog covers process death).
     *
     * Every [KEEPALIVE_INTERVAL_MS]: refresh the session status (consumption,
     * ledger), detect a node-side close, then settle via the Payer math:
     * audit the node-reported usage against the locally sampled WireGuard
     * stats, and issue a fresh voucher whenever the pre-paid headroom drops
     * below half a prepay block (protocol §6.6), topping the escrow up when
     * it runs low.
     */
    private fun startKeepalive() {
        keepaliveJob?.cancel()
        keepaliveLoopCount = 0
        keepaliveJob = scope.launch {
            while (true) {
                delay(KEEPALIVE_INTERVAL_MS)
                val session = live ?: break
                keepaliveLoopCount++

                val status = runCatching {
                    nodeApi.getSession(session.node.uri, session.sessionId, session.sessionKeyPair)
                }.getOrNull()?.getOrNull()

                if (status?.status == SESSION_STATUS_CLOSED) {
                    // Node closed the session (escrow exhausted or node
                    // policy). NEVER call disconnect() from inside this
                    // coroutine: disconnect() cancels keepaliveJob — its own
                    // job — so the suspension points in the teardown would
                    // throw CancellationException and abort the teardown
                    // mid-way (tunnel left up, persisted session left in the
                    // store = zombie). Break out and run the teardown on the
                    // parent scope.
                    live = null
                    break
                }

                status?.let { snapshot ->
                    _sessionState.value = _sessionState.value.copy(
                        consumption = snapshot.consumption ?: _sessionState.value.consumption,
                        ledger = snapshot.ledger ?: _sessionState.value.ledger,
                        stats = vpnTunnel.stats.value,
                    )
                }

                val ledger = status?.ledger
                val consumption = status?.consumption

                // Audit: the node's byte counters must stay within
                // tolerance of what the local WireGuard tunnel measured;
                // a cheating node gets reported instead of paid.
                val localStats = vpnTunnel.stats.value
                val nodeUsage = consumption?.usage
                if (nodeUsage != null && localStats != null) {
                    val discrepancy = PayerMath.auditUsage(
                        reportedRxBytes = nodeUsage.rxBytes,
                        reportedTxBytes = nodeUsage.txBytes,
                        localRxBytes = localStats.rxBytes.toULong().coerceAtLeast(0u),
                        localTxBytes = localStats.txBytes.toULong().coerceAtLeast(0u),
                    )
                    if (discrepancy != null && keepaliveLoopCount % AUDIT_ALERT_EVERY_N_LOOPS == 0L) {
                        notificationCenter.showPaymentIssue("Usage audit: $discrepancy")
                    }
                }

                // Settlement: issue a voucher when pre-paid headroom drops
                // below half a prepay block (protocol §6.6).
                val escrow = ledger?.escrowBaseUnits
                if (escrow != null && escrow > 0uL && session.price > 0uL) {
                    val blockOwed = PayerMath.prepayBlock(session.basis, session.price, PREPAY_BLOCK_BYTES)
                    val nodeCumulative = ledger.cumulativeBaseUnits ?: lastVoucherCumulative
                    lastVoucherCumulative = max(nodeCumulative, lastVoucherCumulative)

                    // Recompute owed from the AUDITED usage (local stats
                    // preferred; node usage only when local is unavailable).
                    val usage = consumption?.usage
                    val localTotal = localStats?.let {
                        (it.rxBytes.toULong().coerceAtLeast(0u) + it.txBytes.toULong().coerceAtLeast(0u))
                    }
                    val amount = localTotal ?: (usage?.let { it.rxBytes + it.txBytes }) ?: 0uL
                    val owed = PayerMath.owed(session.basis, session.price, amount)

                    val nextCumulative = PayerMath.nextCumulative(
                        escrow = escrow,
                        paid = lastVoucherCumulative,
                        owed = owed,
                        blockOwed = blockOwed,
                    )
                    val headroom = PayerMath.headroom(escrow, lastVoucherCumulative)
                    if (nextCumulative > lastVoucherCumulative) {
                        // Advance the bookkeeping ONLY when the node accepted
                        // the voucher; on failure the same cumulative is
                        // retried next tick.
                        if (postVoucher(session, nextCumulative).isSuccess) {
                            lastVoucherCumulative = nextCumulative
                        }
                    } else if (headroom < blockOwed / 2uL && lastVoucherCumulative < escrow) {
                        // Top up the escrow so the channel can keep paying.
                        val signer = walletManager.txSigner()
                        if (signer != null) {
                            programClient.fundChannels(
                                env = environment,
                                signer = signer,
                                channelPda = session.channelPda,
                                amount = TOPUP_BASE_UNITS,
                            ).onFailure {
                                notificationCenter.showEscrowLow(
                                    "${formatDvpn(headroom)} DVPN",
                                )
                                notificationCenter.showPaymentIssue(
                                    "Escrow top-up failed: ${it.message}",
                                )
                            }
                        } else {
                            notificationCenter.showEscrowLow(
                                "${formatDvpn(headroom)} DVPN",
                            )
                        }
                    } else if (headroom < ESCROW_MARGIN_BASE_UNITS * 2uL) {
                        notificationCenter.showEscrowLow(
                            "${formatDvpn(headroom)} DVPN",
                        )
                    }
                } else {
                    // No ledger or price available: keep the legacy cadence
                    // so the node still receives periodic settlement.
                    val consumed = ledger?.cumulativeBaseUnits
                        ?: consumption?.owedBaseUnits
                        ?: lastVoucherCumulative
                    lastVoucherCumulative = max(consumed, lastVoucherCumulative)
                    if (keepaliveLoopCount % VOUCHER_EVERY_N_LOOPS == 0L) {
                        postVoucher(session, lastVoucherCumulative)
                    }
                }

                // Best-effort SSE check for server-pushed voucher requests
                // (protocol §6.6): a `voucher_request` event means the node
                // wants settlement right now.
                if (keepaliveLoopCount % SSE_EVERY_N_LOOPS == 0L) {
                    pollSseVoucherRequest(session)
                }
            }
        }
        // The loop exited: either `live` vanished (disconnect elsewhere) or
        // the node closed the session (live = null above). Run the full
        // teardown on the PARENT scope — never inside the keepalive job.
        if (live == null && _sessionState.value.event !is SessionEvent.Disconnected) {
            scope.launch {
                runCatching { disconnect(userInitiated = false) }
                notificationCenter.showTunnelLost()
            }
        }
    }

    /**
     * Reads the session's SSE stream for a short window and immediately
     * settles any `voucher_request` event with a fresh voucher.
     */
    private suspend fun pollSseVoucherRequest(session: LiveSession) {
        val events = runCatching {
            nodeApi.pollEvents(
                session.node.uri,
                session.sessionId,
                session.sessionKeyPair,
                timeoutMs = SSE_WINDOW_MS,
            )
        }.getOrNull()?.getOrNull() ?: return
        val request = events.firstOrNull { it.first == SSE_EVENT_VOUCHER_REQUEST } ?: return
        val position = runCatching {
            json.decodeFromString(PositionInfo.serializer(), request.second)
        }.getOrNull() ?: return
        val escrow = position.ledger?.escrowBaseUnits ?: return
        val owed = position.consumption?.owedBaseUnits ?: return
        val blockOwed = if (session.price > 0uL) {
            PayerMath.prepayBlock(session.basis, session.price, PREPAY_BLOCK_BYTES)
        } else {
            0uL
        }
        val nextCumulative = PayerMath.nextCumulative(
            escrow = escrow,
            paid = lastVoucherCumulative,
            owed = owed,
            blockOwed = blockOwed,
        )
        if (nextCumulative > lastVoucherCumulative) {
            if (postVoucher(session, nextCumulative).isSuccess) {
                lastVoucherCumulative = nextCumulative
            }
        }
    }

    /**
     * Signs and posts a channel voucher attesting [cumulative] consumed base
     * units.
     *
     * @return success only when the node accepted the voucher. Callers must
     *   NOT advance their bookkeeping on failure — a silently-swallowed
     *   failed POST used to mark the amount as settled even though the node
     *   never received it (session later killed for non-payment with no
     *   client-side signal). Retrying the same cumulative next tick is the
     *   correct behavior.
     */
    private suspend fun postVoucher(
        session: LiveSession,
        cumulative: ULong,
    ): Result<Unit> {
        if (cumulative == 0uL) return Result.success(Unit)
        return runCatching {
            val voucher: SignedVoucher = VoucherSigner.signChannelVoucher(
                keyPair = session.sessionKeyPair,
                channelPda = session.channelPda,
                openedAt = session.channelOpenedAt,
                cumulative = cumulative,
            )
            nodeApi.postVoucher(
                uri = session.node.uri,
                channel = session.channelPda,
                voucher = voucher,
                signer = session.sessionKeyPair,
            ).getOrThrow()
        }
    }

    /** Final voucher at disconnect time, attesting the last consumption. */
    private suspend fun settleFinalVoucher(session: LiveSession, signer: network.sentinel.dvpn.core.solana.transaction.TxSigner) {
        val status = runCatching {
            nodeApi.getSession(session.node.uri, session.sessionId, session.sessionKeyPair)
        }.getOrNull()?.getOrNull()
        val final = status?.ledger?.cumulativeBaseUnits
            ?: status?.consumption?.owedBaseUnits
            ?: lastVoucherCumulative
        lastVoucherCumulative = max(final, lastVoucherCumulative)
        // Retry the final voucher a few times: it settles the exact last
        // consumption, so a single node hiccup at disconnect must not lose
        // it (the node would otherwise redeem less than owed or kill the
        // channel with unredeemed usage).
        repeat(3) {
            if (postVoucher(session, lastVoucherCumulative).isSuccess) return
            kotlinx.coroutines.delay(1_000L)
        }
    }

    // ------------------------------------------------------------------
    // Final channel close (grace-period follower)
    // ------------------------------------------------------------------

    /**
     * Pending final `closeChannel` jobs, keyed by channel PDA (base58).
     * Cancelling happens implicitly: each job checks the channel state
     * before sending.
     */
    private val finalCloseJobs = mutableMapOf<String, Job>()

    /**
     * Schedules the final `closeChannel` after the on-chain grace window
     * (`config.channel_close_grace_seconds`, protocol §5.3). The wallet
     * screen can also trigger it manually via
     * [network.sentinel.dvpn.app.screens.wallet.WalletViewModel].
     */
    internal fun scheduleFinalClose(channelPda: Pubkey) {
        val key = channelPda.toBase58()
        if (finalCloseJobs[key]?.isActive == true) return
        finalCloseJobs[key] = scope.launch {
            val graceSeconds: Long = runCatching {
                programClient.configOf(environment).getOrNull()
                    ?.channelCloseGraceSeconds?.toLong()
            }.getOrNull() ?: DEFAULT_CLOSE_GRACE_SECONDS
            // Small extra delay so the node's own redemption lands first.
            val graceMillis = graceSeconds * 1_000L + FINAL_CLOSE_EXTRA_DELAY_MS
            delay(graceMillis)
            val signer = walletManager.txSigner() ?: return@launch
            finalizeChannelClose(channelPda, signer)
            finalCloseJobs.remove(key)
        }
    }

    /**
     * Sends the final `closeChannel` for [channelPda] when its state allows
     * it (CLOSING and grace elapsed). Returns a message for the caller.
     */
    internal suspend fun finalizeChannelClose(
        channelPda: Pubkey,
        signer: network.sentinel.dvpn.core.solana.transaction.TxSigner,
    ): Result<Unit> {
        val channel = programClient.fetchChannel(environment, channelPda).getOrNull()
        if (channel == null) {
            return Result.failure(IllegalStateException("channel account no longer exists"))
        }
        if (!channel.isClosing) {
            return Result.failure(IllegalStateException("channel is not in CLOSING state"))
        }
        val nodePda = channel.node
        val userPda = programClient.findUserPda(environment, channel.owner)
        return programClient.closeChannel(
            env = environment,
            signer = signer,
            channelPda = channelPda,
            userPda = userPda,
            nodePda = nodePda,
            rentRecipient = channel.rentRecipient,
        )
    }

    // ------------------------------------------------------------------
    // Small helpers
    // ------------------------------------------------------------------

    private fun sessionKeyPairOf(session: LiveSession?): Ed25519KeyPair? = session?.sessionKeyPair

    private fun setEvent(event: SessionEvent, node: NodeInfo?) {
        _sessionState.value = _sessionState.value.copy(event = event, node = node ?: _sessionState.value.node)
        emit(event)
    }

    private fun emit(event: SessionEvent) {
        _events.tryEmit(event)
    }

    /** Fails the flow: state → Failed, alert notification, failure result. */
    private fun fail(message: String): Result<Unit> {
        val event = SessionEvent.Failed(message)
        _sessionState.value = _sessionState.value.copy(event = event)
        emit(event)
        return Result.failure(IllegalStateException(message))
    }

    /** Base units → DVPN display string (Devnet mint: 6 decimals). */
    private fun formatDvpn(baseUnits: ULong): String =
        "%.4f".format(baseUnits.toLong() / 1_000_000.0)

    companion object {
        /** Default channel escrow: 200_000 base units = 0.2 DVPN (6 decimals). */
        const val ESCROW_DEFAULT_BASE_UNITS: ULong = 200_000u

        /** Escrow top-up amount per top-up transaction, in base units. */
        const val TOPUP_BASE_UNITS: ULong = 200_000u

        /** In-process keepalive cadence (voucher/status refresh). */
        const val KEEPALIVE_INTERVAL_MS: Long = 20_000L

        /** Max auto-reconnect attempts after tunnel death. */
        const val MAX_RECONNECT_ATTEMPTS: Int = 3

        /** Backoff before reconnect attempt N (index N-1), in milliseconds. */
        val RECONNECT_BACKOFF_MS: LongArray = longArrayOf(2_000, 5_000, 10_000)

        /** Consumption headroom before an escrow top-up is triggered. */
        const val ESCROW_MARGIN_BASE_UNITS: ULong = 50_000u

        /** Post a settlement voucher every Nth keepalive tick (legacy cadence). */
        const val VOUCHER_EVERY_N_LOOPS: Long = 3

        /**
         * Configured prepay block, in BYTES of billed usage (protocol §6.4);
         * floored by [PayerMath.prepayBlock] to `unit/price + 1` so a block
         * always costs at least 2 base units.
         */
        const val PREPAY_BLOCK_BYTES: ULong = 250_000_000uL

        /** Audit a node's reported usage every Nth keepalive tick. */
        const val AUDIT_ALERT_EVERY_N_LOOPS: Long = 3

        /** Poll the SSE stream for `voucher_request` events every Nth tick. */
        const val SSE_EVERY_N_LOOPS: Long = 3

        /** How long each SSE poll window stays open. */
        const val SSE_WINDOW_MS: Long = 3_000L

        /** SSE event name the node sends when it wants a voucher. */
        const val SSE_EVENT_VOUCHER_REQUEST: String = "voucher_request"

        /** Fallback tunnel interface address when the node sends none. */
        const val DEFAULT_INTERFACE_ADDRESS: String = "10.8.0.2/32"

        private const val CHANNEL_ID_BYTES = 32
        private const val CREDENTIAL_TYPE_CHANNEL = "channel"
        private const val SESSION_STATUS_CLOSED = "closed"

        /** Lenient JSON for decoding SSE payloads. */
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        /** Fallback grace window when the on-chain config is unreadable. */
        const val DEFAULT_CLOSE_GRACE_SECONDS: Long = 300L

        /** Extra delay after the grace window before the final close tx. */
        const val FINAL_CLOSE_EXTRA_DELAY_MS: Long = 5_000L

        /**
         * Maps an error to the friendly protocol taxonomy message when it is
         * a [SentinelApiException], else its raw message.
         */
        fun friendly(error: Throwable): String =
            (error as? SentinelApiException)?.friendlyMessage ?: (error.message ?: error.toString())
    }
}
