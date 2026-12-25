package network.sentinel.dvpn.app.screens.wallet

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import network.sentinel.dvpn.app.MainViewModel
import network.sentinel.dvpn.app.R
import network.sentinel.dvpn.app.ui.common.components.ConfirmDialog
import network.sentinel.dvpn.app.ui.common.components.StatCard
import network.sentinel.dvpn.app.ui.common.util.Formats
import network.sentinel.dvpn.app.ui.theme.LocalStatusColors
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.wallet.security.BiometricGate

/**
 * Wallet tab, state-driven:
 *
 * - NoWallet  → hero with Create / Import (24-word field, validated on submit).
 * - ShowMnemonic → one-time reveal of the 24 words with the save-confirmation
 *   checkbox; consumed via WalletManager exactly once.
 * - WalletView → address (short/full + copy + explorer), balances, the active
 *   session channel with escrow figures and a start-close button, reveal
 *   seed phrase (biometric-gated), lock and double-confirmed wipe.
 */
@Composable
fun WalletScreen(
    mainViewModel: MainViewModel,
    walletViewModel: WalletViewModel = hiltViewModel(),
) {
    val uiState by walletViewModel.uiState.collectAsStateWithLifecycle()
    val sessionState by walletViewModel.sessionState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // One-shot events are surfaced as a native dialog (project rule: no
    // snackbars / transient text). MnemonicRevealed is consumed below.
    var eventMessage by remember { mutableStateOf<String?>(null) }
    var eventIsError by remember { mutableStateOf(false) }
    LaunchedEffect(walletViewModel) {
        walletViewModel.events.collect { event ->
            when (event) {
                is WalletEvent.Info -> {
                    eventIsError = false
                    eventMessage = event.message
                }
                is WalletEvent.Error -> {
                    eventIsError = true
                    eventMessage = event.message
                }
                is WalletEvent.MnemonicRevealed -> Unit // handled below
            }
        }
    }
    eventMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { eventMessage = null },
            title = {
                Text(
                    text = stringResource(
                        if (eventIsError) R.string.wallet_event_error_title
                        else R.string.wallet_event_info_title,
                    ),
                )
            },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { eventMessage = null }) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }
    // Biometric-gated reveal result, held only in composition memory.
    var revealedWords by remember { mutableStateOf<List<String>?>(null) }

    when (val state = uiState) {
        WalletUiState.NoWallet -> NoWalletContent(
            onCreate = walletViewModel::createWallet,
            onImport = walletViewModel::importMnemonic,
        )

        is WalletUiState.ShowMnemonic -> MnemonicRevealContent(
            words = state.words,
            onConfirmSaved = walletViewModel::confirmMnemonicSaved,
        )

        is WalletUiState.Locked -> LockedContent(
            publicKeyBase58 = state.publicKeyBase58,
            onUnlock = {
                val activity = context as? FragmentActivity
                when {
                    activity == null ->
                        showUnlockFailed(context) { eventIsError = true; eventMessage = it }

                    BiometricGate.canAuthenticate(activity) ->
                        BiometricGate.authenticate(
                            activity = activity,
                            title = context.getString(R.string.wallet_unlock_title),
                            subtitle = context.getString(R.string.wallet_unlock_subtitle),
                            onSuccess = Runnable { walletViewModel.unlock() },
                            onError = { reason ->
                                // Not a silent drop: the user tapped Unlock
                                // and something went wrong — say what.
                                eventIsError = true
                                eventMessage = reason
                            },
                        )

                    else -> showUnlockUnavailable(context) {
                        eventIsError = true; eventMessage = it
                    }
                }
            },
        )

        is WalletUiState.WalletView -> WalletViewContent(
            state = state.copy(
                activeChannelPda = sessionState.channelPda,
            ),
            onRefresh = walletViewModel::refreshBalances,
            onLock = walletViewModel::lock,
            onWipe = walletViewModel::wipeWallet,
            onStartCloseChannel = walletViewModel::startCloseChannel,
            onFinalCloseChannel = walletViewModel::finalCloseChannel,
            onWithdrawUserBalance = walletViewModel::withdrawUserBalance,
            onReveal = {
                val activity = context as? FragmentActivity
                when {
                    activity == null ->
                        showUnlockFailed(context) { eventIsError = true; eventMessage = it }

                    BiometricGate.canAuthenticate(activity) ->
                        BiometricGate.authenticate(
                            activity = activity,
                            title = context.getString(R.string.wallet_reveal_title),
                            subtitle = context.getString(R.string.wallet_reveal_subtitle),
                            onSuccess = Runnable { walletViewModel.revealMnemonic() },
                            onError = { reason ->
                                eventIsError = true
                                eventMessage = reason
                            },
                        )

                    else -> showUnlockUnavailable(context) {
                        eventIsError = true; eventMessage = it
                    }
                }
            },
        )
    }

    // Consume the reveal event into local display state.
    LaunchedEffect(walletViewModel) {
        walletViewModel.events.collect { event ->
            if (event is WalletEvent.MnemonicRevealed) {
                revealedWords = event.words
            }
        }
    }
    revealedWords?.let { words ->
        RevealDialog(
            words = words,
            onDismiss = { revealedWords = null },
        )
    }
}

/** The auth prompt could not even be shown (no activity / broken setup). */
private fun showUnlockFailed(
    context: android.content.Context,
    show: (String) -> Unit,
) {
    show(context.getString(R.string.wallet_auth_unavailable))
}

/**
 * No usable authenticator on this device: no enrolled biometric AND no
 * device credential (PIN/pattern/password). Explains the exact remedy
 * instead of a generic "something went wrong".
 */
private fun showUnlockUnavailable(
    context: android.content.Context,
    show: (String) -> Unit,
) {
    show(context.getString(R.string.wallet_auth_none_enrolled))
}

/**
 * Locked wallet: address visible, secrets not. Unlock requires the
 * biometric / device-credential gate; this screen is the ONLY unlock
 * entry point after a fresh app start.
 */
@Composable
private fun LockedContent(
    publicKeyBase58: String,
    onUnlock: () -> Unit,
) {    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.wallet_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Icon(
            imageVector = Icons.Filled.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Text(
            text = stringResource(R.string.wallet_locked_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.wallet_locked_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        SelectionContainer {
            Text(
                text = publicKeyBase58,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Button(
            onClick = onUnlock,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.wallet_unlock_action))
        }
    }
}

/** Hero: create a new wallet or import an existing 12/24-word mnemonic. */
@Composable
private fun NoWalletContent(
    onCreate: () -> Unit,
    onImport: (List<String>) -> Unit,
) {
    var showImport by rememberSaveable { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importError by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.wallet_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Icon(
            imageVector = Icons.Filled.AccountBalanceWallet,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Text(
            text = stringResource(R.string.wallet_no_wallet_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.wallet_no_wallet_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = onCreate,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.wallet_create))
        }

        if (!showImport) {
            OutlinedButton(
                onClick = { showImport = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.wallet_import_toggle))
            }
        } else {
            OutlinedTextField(
                value = importText,
                onValueChange = {
                    importText = it
                    importError = null
                },
                label = { Text(stringResource(R.string.wallet_import_label)) },
                supportingText = {
                    Text(importError ?: stringResource(R.string.wallet_import_hint))
                },
                isError = importError != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )
            Button(
                onClick = {
                    val words = importText.trim().split(Regex("\\s+"))
                        .filter { it.isNotEmpty() }
                    if (words.size != 12 && words.size != 24) {
                        importError = "Seed phrase must have exactly 12 or 24 words"
                    } else {
                        onImport(words)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.wallet_import_submit))
            }
        }
    }
}

/** One-time 24-word reveal with warning, numbered grid and save-confirm. */
@Composable
private fun MnemonicRevealContent(
    words: List<String>,
    onConfirmSaved: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var savedChecked by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.wallet_mnemonic_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Card(
            colors = CardDefaults.cardColors(
                containerColor = LocalStatusColors.current.warningContainer,
            ),
        ) {
            Text(
                text = stringResource(R.string.wallet_mnemonic_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalStatusColors.current.warning,
                modifier = Modifier.padding(14.dp),
            )
        }

        // Numbered word grid; selectable so users can long-press-copy.
        SelectionContainer {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(((words.size + 1) / 2 * 44).dp),
                userScrollEnabled = false,
            ) {
                itemsIndexed(words) { index, word ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "#${index + 1}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 8.dp),
                        )
                        Text(
                            text = word,
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = {
                clipboard.setText(
                    AnnotatedString(words.joinToString(" ") { it }),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.wallet_mnemonic_copy))
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = savedChecked,
                onCheckedChange = { savedChecked = it },
            )
            Text(
                text = stringResource(R.string.wallet_mnemonic_saved_check),
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        Button(
            onClick = onConfirmSaved,
            enabled = savedChecked,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.wallet_mnemonic_done))
        }
    }
}

/** Unlocked wallet: address, balances, active channel, sensitive actions. */
@Composable
private fun WalletViewContent(
    state: WalletUiState.WalletView,
    onRefresh: () -> Unit,
    onLock: () -> Unit,
    onWipe: () -> Unit,
    onStartCloseChannel: (Pubkey) -> Unit,
    onFinalCloseChannel: (Pubkey) -> Unit,
    onWithdrawUserBalance: () -> Unit,
    onReveal: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var showFullAddress by rememberSaveable { mutableStateOf(false) }
    var showWipe1 by rememberSaveable { mutableStateOf(false) }
    var showWipe2 by rememberSaveable { mutableStateOf(false) }

    if (showWipe1) {
        ConfirmDialog(
            title = stringResource(R.string.wallet_wipe_title),
            text = stringResource(R.string.wallet_wipe_text_1),
            confirmText = stringResource(R.string.action_continue),
            onConfirm = {
                showWipe1 = false
                showWipe2 = true
            },
            onDismiss = { showWipe1 = false },
            destructive = true,
        )
    }
    if (showWipe2) {
        ConfirmDialog(
            title = stringResource(R.string.wallet_wipe_title),
            text = stringResource(R.string.wallet_wipe_text_2),
            confirmText = stringResource(R.string.wallet_wipe_confirm),
            onConfirm = {
                showWipe2 = false
                onWipe()
            },
            onDismiss = { showWipe2 = false },
            destructive = true,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.wallet_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.action_refresh_balances),
                )
            }
            IconButton(onClick = onLock) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.wallet_lock),
                )
            }
        }

        // Address card: short by default, tap toggle to full, copy button.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = stringResource(R.string.wallet_address_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (showFullAddress) state.publicKeyBase58
                        else Formats.shortKey(state.publicKeyBase58),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 4.dp),
                        maxLines = if (showFullAddress) 2 else 1,
                    )
                    IconButton(
                        onClick = { showFullAddress = !showFullAddress },
                    ) {
                        Text(
                            text = stringResource(
                                if (showFullAddress) R.string.wallet_address_short
                                else R.string.wallet_address_full,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(state.publicKeyBase58))
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = stringResource(R.string.wallet_copy_address),
                        )
                    }
                }
                TextButton(onClick = {
                    // Solscan with the devnet cluster — explorer.solana.com
                    // without ?cluster=devnet shows an empty mainnet page.
                    val url = "https://solscan.io/account/${state.publicKeyBase58}?cluster=devnet"
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                    )
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.wallet_view_explorer))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatCard(
                label = stringResource(R.string.stat_sol_balance),
                value = state.solLamports?.let { Formats.formatSol(it) }
                    ?: stringResource(R.string.stat_unknown),
                modifier = Modifier.weight(1f),
            )
            StatCard(
                label = stringResource(R.string.stat_dvpn_balance),
                value = state.dvpnBaseUnits?.let { Formats.formatDvpn(it) }
                    ?: stringResource(R.string.stat_unknown),
                modifier = Modifier.weight(1f),
            )
        }

        // ---- DVPN token accounts breakdown ----------------------------
        // Devnet balances often live in auxiliary token accounts, so the
        // per-account breakdown (ATA first) is shown whenever the wallet
        // holds tDVPN anywhere. Zero total gets an explicit empty-state hint
        // instead of a bare "0.0000".
        val accounts = state.dvpnAccounts
        if (!accounts.isNullOrEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.wallet_token_accounts_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    accounts.take(6).forEach { account ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = Formats.shortKey(account.account.toBase58()) +
                                    if (account.isAta) {
                                        " · " + stringResource(R.string.wallet_token_account_ata)
                                    } else {
                                        ""
                                    },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = Formats.dvpnNumber(account.amountBaseUnits),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    if (accounts.size > 6) {
                        Text(
                            text = stringResource(
                                R.string.wallet_token_accounts_more,
                                accounts.size - 6,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else if (state.dvpnBaseUnits != null && state.dvpnBaseUnits == 0uL) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.wallet_no_tokens_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.wallet_no_tokens_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ---- On-chain channels of this wallet ---------------------------
        Text(
            text = stringResource(R.string.wallet_channels_title),
            style = MaterialTheme.typography.titleMedium,
        )
        val walletChannels = state.channels
        if (walletChannels == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.wallet_no_channel),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else if (walletChannels.isEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.wallet_no_channel),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            walletChannels.forEach { channel ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val activeChannel = channel.pda == state.activeChannelPda
                        Text(
                            text = stringResource(
                                if (channel.isClosing) {
                                    R.string.wallet_channel_closing
                                } else if (activeChannel) {
                                    R.string.wallet_channel_active
                                } else {
                                    R.string.wallet_channel_open
                                },
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = when {
                                channel.isClosing -> MaterialTheme.colorScheme.tertiary
                                activeChannel -> LocalStatusColors.current.connected
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                        Text(
                            text = stringResource(R.string.wallet_channel_pda) + " " +
                                Formats.shortKey(channel.pda.toBase58()),
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = stringResource(
                                R.string.wallet_channel_escrow,
                                Formats.dvpnNumber(
                                    if (channel.redeemed >= channel.escrow) 0uL
                                    else channel.escrow - channel.redeemed,
                                ),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.wallet_channel_redeemed,
                                Formats.dvpnNumber(channel.redeemed),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (channel.isOpen) {
                                OutlinedButton(
                                    onClick = { onStartCloseChannel(channel.pda) },
                                    enabled = !state.channelClosing && !activeChannel,
                                ) {
                                    if (state.channelClosing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.wallet_channel_close))
                                }
                            } else if (channel.isClosing) {
                                OutlinedButton(
                                    onClick = { onFinalCloseChannel(channel.pda) },
                                    enabled = !state.busy,
                                ) {
                                    if (state.busy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.wallet_channel_finalize))
                                }
                            }
                        }
                        Text(
                            text = stringResource(
                                if (channel.isClosing) {
                                    R.string.wallet_channel_settle_note_closing
                                } else {
                                    R.string.wallet_channel_settle_note
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (state.userBalanceBaseUnits != null && state.userBalanceBaseUnits > 0uL) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.wallet_user_balance,
                            Formats.dvpnNumber(state.userBalanceBaseUnits),
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.wallet_user_balance_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onWithdrawUserBalance,
                        enabled = !state.busy,
                    ) {
                        if (state.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        }
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.wallet_withdraw_user_balance))
                    }
                }
            }
        }

        HorizontalDivider()

        // ---- Sensitive actions ------------------------------------------
        OutlinedButton(onClick = onReveal, modifier = Modifier.fillMaxWidth()) {
            Icon(
                imageVector = Icons.Filled.Visibility,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.wallet_reveal))
        }
        OutlinedButton(
            onClick = { showWipe1 = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteForever,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = stringResource(R.string.wallet_wipe),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Post-biometric mnemonic dialog; cleared from memory on dismiss. */
@Composable
private fun RevealDialog(
    words: List<String>,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wallet_reveal_title)) },
        text = {
            SelectionContainer {
                Text(
                    text = words.joinToString(" "),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
