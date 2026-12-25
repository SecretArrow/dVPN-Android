package network.sentinel.dvpn.app.screens.wallet

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import network.sentinel.dvpn.app.session.ActiveSessionState
import network.sentinel.dvpn.app.session.SessionOrchestrator
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.ChannelInfo
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient.DvpnAccount
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.wallet.ActiveWallet
import network.sentinel.dvpn.core.wallet.WalletLockState
import network.sentinel.dvpn.core.wallet.WalletManager
import javax.inject.Inject

/**
 * Immutable wallet screen states. Exactly one is rendered at a time:
 *
 * - [NoWallet]     — no encrypted mnemonic on device; hero create/import UI.
 * - [ShowMnemonic] — a freshly created wallet; the 24 words are shown ONCE.
 * - [Locked]       — an existing wallet that is locked (fresh app start or
 *   explicit lock); shows the address + a biometric unlock button. Without
 *   this state a locked wallet used to render as NoWallet, hiding the
 *   unlock path entirely and making Connect silently fail.
 * - [WalletView]   — an existing, unlocked wallet with balances + channel.
 */
sealed interface WalletUiState {
    data object NoWallet : WalletUiState

    /** @param words the 24 mnemonic words in order; shown exactly once. */
    data class ShowMnemonic(val words: List<String>) : WalletUiState

    /** @param publicKeyBase58 the locked wallet's address (safe to display). */
    data class Locked(val publicKeyBase58: String) : WalletUiState

    /**
     * @param publicKeyBase58 full address for copy/explorer actions.
     * @param solLamports / [dvpnBaseUnits] null until fetched or on failure.
     * @param dvpnAccounts per-token-account breakdown of the DVPN balance
     *   (ATA first); null until fetched, empty = wallet holds no tDVPN.
     * @param channels ALL on-chain channels of the wallet (open + closing).
     * @param channelClosing true while a startCloseChannel tx is in flight.
     * @param userBalanceBaseUnits refundable balance parked in the `user` PDA.
     * @param busy generic in-flight marker for close/withdraw actions.
     */
    data class WalletView(
        val publicKeyBase58: String,
        val solLamports: ULong?,
        val dvpnBaseUnits: ULong?,
        val dvpnAccounts: List<DvpnAccount>?,
        val channels: List<ChannelInfo>?,
        val channelClosing: Boolean,
        val userBalanceBaseUnits: ULong?,
        val busy: Boolean,
        /** Filled by the screen: the ACTIVE session's channel PDA, if any. */
        val activeChannelPda: Pubkey? = null,
    ) : WalletUiState
}

/** One-shot side effects surfaced as UI events (snackbars, reveal payload). */
sealed interface WalletEvent {
    /** Human-readable status message. */
    data class Info(val message: String) : WalletEvent

    /** Human-readable error message. */
    data class Error(val message: String) : WalletEvent

    /**
     * Mnemonic words released AFTER the UI verified the user with the
     * biometric gate; delivered as an event so the words never sit in a
     * state snapshot or saved instance state.
     */
    data class MnemonicRevealed(val words: List<String>) : WalletEvent
}

/**
 * Wallet tab ViewModel: drives the create / import / mnemonic-reveal / view
 * lifecycle on top of [WalletManager], fetches balances via
 * [SentinelProgramClient], lists ALL on-chain channels of the wallet
 * (memcmp-filtered `getProgramAccounts`) with per-channel reclaim actions
 * (start close / final close after the grace window / withdraw returned
 * escrow from the `user` PDA), and mirrors the active session's channel
 * from [SessionOrchestrator].
 */
@HiltViewModel
class WalletViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val programClient: SentinelProgramClient,
    private val environment: SentinelEnvironment,
    private val sessionOrchestrator: SessionOrchestrator,
) : ViewModel() {

    private val _events = MutableSharedFlow<WalletEvent>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<WalletEvent> = _events.asSharedFlow()

    /** Live session state (channel PDA of the active session). */
    val sessionState: StateFlow<ActiveSessionState> = sessionOrchestrator.sessionState

    private val balances = MutableStateFlow<Pair<ULong?, ULong?>?>(null)
    private val dvpnAccounts = MutableStateFlow<List<DvpnAccount>?>(null)
    private val channels = MutableStateFlow<List<ChannelInfo>?>(null)
    private val channelClosing = MutableStateFlow(false)
    private val userBalance = MutableStateFlow<ULong?>(null)
    private val busy = MutableStateFlow(false)

    /** Staged 24 words of a just-created wallet; cleared on confirm. */
    private val mnemonicWords = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())

    /** Wallet + lock + balances + channels combined into renderable state. */
    @Suppress("UNCHECKED_CAST")
    val uiState: StateFlow<WalletUiState> = combine(
        combine(
            walletManager.activeWallet,
            walletManager.lockState,
            balances,
            dvpnAccounts,
        ) { active, lock, bal, accounts ->
            arrayOf(active, lock, bal, accounts)
        },
        combine(
            channels,
            channelClosing,
            userBalance,
            busy,
            mnemonicWords,
        ) { ch, closing, user, isBusy, words -> arrayOf(ch, closing, user, isBusy, words) },
    ) { head, tail ->
        val active = head[0] as ActiveWallet?
        val lock = head[1] as WalletLockState
        val bal = head[2] as Pair<ULong?, ULong?>?
        val accounts = head[3] as List<DvpnAccount>?
        val ch = tail[0] as List<ChannelInfo>?
        val closing = tail[1] as Boolean
        val user = tail[2] as ULong?
        val isBusy = tail[3] as Boolean
        val words = tail[4] as List<String>
        when {
            active != null && words.isNotEmpty() ->
                WalletUiState.ShowMnemonic(words = words)
            active != null && lock == WalletLockState.UNLOCKED -> WalletUiState.WalletView(
                publicKeyBase58 = active.publicKey.toBase58(),
                solLamports = bal?.first,
                dvpnBaseUnits = bal?.second,
                dvpnAccounts = accounts,
                channels = ch,
                channelClosing = closing,
                userBalanceBaseUnits = user,
                busy = isBusy,
            )
            // A wallet exists but is locked (fresh app start / explicit lock):
            // keep the address visible and offer biometric unlock. Rendering
            // this as NoWallet hid the only unlock path and made every
            // connect attempt fail silently with "Wallet is locked".
            active != null -> WalletUiState.Locked(
                publicKeyBase58 = active.publicKey.toBase58(),
            )
            else -> WalletUiState.NoWallet
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WalletUiState.NoWallet,
    )

    init {
        // Refresh balances whenever the active wallet identity changes.
        viewModelScope.launch {
            walletManager.activeWallet
                .map { it?.publicKey }
                .distinctUntilChanged()
                .collect { owner ->
                    if (owner == null) {
                        balances.value = null
                        dvpnAccounts.value = null
                        channels.value = null
                        userBalance.value = null
                    } else {
                        refreshNow(owner)
                    }
                }
        }
        // Refresh the channel list + user balance when a session's channel
        // changes (new channel opened / channel closed).
        viewModelScope.launch {
            sessionState
                .map { it.channelPda }
                .distinctUntilChanged()
                .collect {
                    walletManager.activeWallet.value?.publicKey?.let { refreshNow(it) }
                }
        }
    }

    /**
     * Fetches SOL + DVPN balances, channels and user balance for [owner].
     *
     * Failure semantics: a failed query KEEPS the previously loaded value —
     * overwriting good data with null on a transient RPC error made the UI
     * claim "no channels / no balance" for a wallet whose funds were
     * perfectly fine on-chain ("my funds disappeared").
     *
     * @return true when every query succeeded.
     */
    private suspend fun refreshNow(owner: Pubkey): Boolean {
        val sol = programClient.solBalance(owner)
        val accounts = runCatching { programClient.dvpnAccounts(environment, owner) }
        val dvpnTotal = accounts.map { list -> list.sumOf { it.amountBaseUnits } }
        var allOk = true
        val solValue = sol.getOrNull()
        if (solValue != null || balances.value == null) {
            balances.value = Pair(solValue, dvpnTotal.getOrNull())
        } else allOk = false
        if (accounts.getOrNull() != null) {
            dvpnAccounts.value = accounts.getOrNull()
        } else allOk = false
        val channelList = programClient.listChannels(environment, owner).getOrNull()
        if (channelList != null) {
            channels.value = channelList
        } else allOk = false
        val user = programClient.fetchUser(environment, owner).getOrNull()
        if (user != null) {
            userBalance.value = user.balanceBaseUnits
        }
        return allOk && solValue != null
    }

    /** Re-queries everything for the active wallet. */
    fun refreshBalances() {
        refresh()
    }

    /** Generates a new 24-word wallet and stages the one-time mnemonic reveal. */
    fun createWallet() {
        viewModelScope.launch {
            walletManager.createWallet()
                .onSuccess {
                    mnemonicWords.value = walletManager.consumeLastCreatedMnemonic()
                        ?.split(' ')
                        .orEmpty()
                    if (mnemonicWords.value.isEmpty()) {
                        // Extremely unlikely; the wallet is usable regardless.
                        _events.tryEmit(WalletEvent.Info("Wallet created"))
                    }
                }
                .onFailure { error ->
                    _events.tryEmit(
                        WalletEvent.Error(error.message ?: "Wallet creation failed"),
                    )
                }
        }
    }

    /** Imports [words] (12 or 24 BIP-39 words); validation errors are emitted. */
    fun importMnemonic(words: List<String>) {
        viewModelScope.launch {
            walletManager.importMnemonic(words)
                .onSuccess { _events.tryEmit(WalletEvent.Info("Wallet imported")) }
                .onFailure { error ->
                    _events.tryEmit(
                        WalletEvent.Error(error.message ?: "Invalid mnemonic"),
                    )
                }
        }
    }

    /** Called after the user confirmed the words were written down. */
    fun confirmMnemonicSaved() {
        mnemonicWords.value = emptyList()
    }

    /** Locks the wallet, zeroizing all in-memory secrets. */
    fun lock() {
        mnemonicWords.value = emptyList()
        walletManager.lock()
    }

    /**
     * Unlocks the stored wallet. The UI MUST have completed a BiometricGate
     * prompt before calling (same contract as revealMnemonic).
     */
    fun unlock() {
        viewModelScope.launch {
            walletManager.unlock()
                .onSuccess { _events.tryEmit(WalletEvent.Info("Wallet unlocked")) }
                .onFailure { error ->
                    _events.tryEmit(
                        WalletEvent.Error(error.message ?: "Unlock failed"),
                    )
                }
        }
    }

    /**
     * Releases the mnemonic as a [WalletEvent.MnemonicRevealed] one-shot.
     * The UI MUST have completed a BiometricGate prompt before calling.
     */
    fun revealMnemonic() {
        val mnemonic = walletManager.revealMnemonic()
        if (mnemonic == null) {
            _events.tryEmit(WalletEvent.Error("Wallet is locked"))
            return
        }
        _events.tryEmit(WalletEvent.MnemonicRevealed(mnemonic.split(' ')))
    }

    /** Wipes the wallet (irreversible); the UI double-confirms first. */
    fun wipeWallet() {
        viewModelScope.launch {
            walletManager.wipe()
                .onSuccess { _events.tryEmit(WalletEvent.Info("Wallet wiped")) }
                .onFailure { error ->
                    _events.tryEmit(WalletEvent.Error(error.message ?: "Wipe failed"))
                }
        }
    }

    /**
     * Starts the delayed on-chain close of [channelPda] (any channel of the
     * wallet, not just the active session's).
     */
    fun startCloseChannel(channelPda: Pubkey) {
        val signer = walletManager.txSigner()
        if (signer == null) {
            _events.tryEmit(WalletEvent.Error("Wallet is locked"))
            return
        }
        viewModelScope.launch {
            channelClosing.value = true
            programClient.startCloseChannel(environment, signer, channelPda)
                .onSuccess {
                    _events.tryEmit(
                        WalletEvent.Info(
                            "Channel close started; it settles on-chain after the rent delay",
                        ),
                    )
                    // Schedule the grace-period follower so the escrow comes
                    // back automatically.
                    sessionOrchestrator.scheduleFinalClose(channelPda)
                }
                .onFailure { error ->
                    _events.tryEmit(
                        WalletEvent.Error(error.message ?: "Close channel failed"),
                    )
                }
            channelClosing.value = false
            refresh()
        }
    }

    /**
     * Finalizes the close of [channelPda] after the grace window; returns
     * `escrow − redeemed` to the wallet's on-chain user balance.
     */
    fun finalCloseChannel(channelPda: Pubkey) {
        val signer = walletManager.txSigner()
        if (signer == null) {
            _events.tryEmit(WalletEvent.Error("Wallet is locked"))
            return
        }
        viewModelScope.launch {
            busy.value = true
            sessionOrchestrator.finalizeChannelClose(channelPda, signer)
                .onSuccess {
                    _events.tryEmit(
                        WalletEvent.Info("Channel closed — unused escrow returned to your balance"),
                    )
                }
                .onFailure { error ->
                    _events.tryEmit(WalletEvent.Error(error.message ?: "Final close failed"))
                }
            busy.value = false
            refresh()
        }
    }

    /**
     * Withdraws the wallet's refundable on-chain balance (unused escrow
     * returned by channel closes) back to its DVPN token account.
     */
    fun withdrawUserBalance() {
        val signer = walletManager.txSigner()
        if (signer == null) {
            _events.tryEmit(WalletEvent.Error("Wallet is locked"))
            return
        }
        viewModelScope.launch {
            busy.value = true
            programClient.withdrawUserBalance(environment, signer)
                .onSuccess {
                    _events.tryEmit(WalletEvent.Info("On-chain balance withdrawn to your wallet"))
                }
                .onFailure { error ->
                    _events.tryEmit(WalletEvent.Error(error.message ?: "Withdraw failed"))
                }
            busy.value = false
            refresh()
        }
    }

    /** Re-queries everything for the active wallet. */
    fun refresh() {
        val owner = walletManager.activeWallet.value?.publicKey ?: return
        viewModelScope.launch {
            val ok = refreshNow(owner)
            if (!ok) {
                _events.tryEmit(
                    WalletEvent.Error("Balance query failed: try again in a moment"),
                )
            }
        }
    }

    /** Explorer URL for the active address (env base + /address/<pubkey>). */
    fun explorerAddressUrl(): String =
        environment.explorerUrl.trimEnd('/') + "/address/" +
            (walletManager.activeWallet.value?.publicKey?.toBase58().orEmpty())
}
