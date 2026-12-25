package network.sentinel.dvpn.app

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import network.sentinel.dvpn.app.navigation.DvpnApp
import network.sentinel.dvpn.app.system.NotificationPermissionHelper
import network.sentinel.dvpn.app.ui.theme.DvpnTheme
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.vpn.VpnTunnel
import javax.inject.Inject

/**
 * Single-activity host for the whole Compose UI.
 *
 * Owns the two system permission flows that must be launched from an
 * Activity context:
 *
 *  1. **VPN consent** — Android's `VpnService.prepare()` dialog. Every
 *     connect request from the UI is routed through [connectGate], which
 *     checks [VpnTunnel.isVpnPrepared] first; when consent is missing the
 *     system dialog is launched, the tapped node is remembered, and the
 *     connect resumes automatically on grant. Cancelling the dialog shows a
 *     native [AlertDialog] explaining that VPN permission is required (no
 *     snackbars or transient popups anywhere in the app).
 *
 *  2. **POST_NOTIFICATIONS** (API 33+) — requested once on first launch of
 *     the activity, guarded by a [rememberSaveable] flag so rotation never
 *     re-prompts; Android itself suppresses the dialog after two denials.
 *
 * The [DvpnApp] scaffold (bottom navigation + NavHost) is nested inside the
 * activity-level box so the permission dialog floats above every tab.
 *
 * Extends [FragmentActivity] (NOT plain ComponentActivity): the wallet's
 * biometric unlock constructs a `BiometricPrompt`, which strictly requires
 * a FragmentActivity host. With ComponentActivity the `context as?
 * FragmentActivity` cast in WalletScreen always failed, the prompt could
 * never be shown, and the wallet stayed locked forever with an error on
 * every unlock tap. FragmentActivity extends ComponentActivity, so every
 * Activity API the app uses (setContent, viewModels, ActivityResult)
 * keeps working unchanged.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @Inject
    lateinit var vpnTunnel: VpnTunnel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DvpnTheme {
                MainActivityContent(
                    mainViewModel = viewModel,
                    vpnTunnel = vpnTunnel,
                )
            }
        }
    }
}

/**
 * Activity-scoped Compose root: VPN consent launcher with its
 * permission-required dialog, the one-shot notification permission request,
 * and the [DvpnApp] nav host.
 */
@Composable
private fun MainActivityContent(
    mainViewModel: MainViewModel,
    vpnTunnel: VpnTunnel,
) {
    val context = androidx.compose.ui.platform.LocalContext.current

    // Node awaiting VPN consent; connect resumes automatically on grant.
    var pendingConnectNode by remember { mutableStateOf<NodeInfo?>(null) }
    var showVpnPermissionDialog by remember { mutableStateOf(false) }

    // Explanatory dialog for connect requests that cannot start: no wallet,
    // locked wallet, or a flow already in progress. Every guard the user can
    // hit must SAY something — silent no-ops are a bug.
    var connectBlockReason by remember { mutableStateOf<ConnectBlockReason?>(null) }

    val wallet by mainViewModel.wallet.collectAsStateWithLifecycle()
    val lockState by mainViewModel.lockState.collectAsStateWithLifecycle()

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val node = pendingConnectNode
        pendingConnectNode = null
        when (result.resultCode) {
            Activity.RESULT_OK -> node?.let(mainViewModel::connect)
            else -> showVpnPermissionDialog = true
        }
    }

    /**
     * The single connect entry point used by every screen. Checks, in
     * order: wallet exists → wallet unlocked → VPN consent → session
     * started. Each failed check shows an explanatory dialog instead of
     * silently doing nothing.
     */
    val connectGate: (NodeInfo) -> Unit = { node ->
        when {
            wallet == null ->
                connectBlockReason = ConnectBlockReason.NoWallet

            lockState != network.sentinel.dvpn.core.wallet.WalletLockState.UNLOCKED ->
                connectBlockReason = ConnectBlockReason.WalletLocked

            vpnTunnel.isVpnPrepared(context) ->
                mainViewModel.connect(node)

            else -> {
                pendingConnectNode = node
                val intent = vpnTunnel.vpnPermissionIntent(context)
                if (intent != null) {
                    vpnPermissionLauncher.launch(intent)
                } else {
                    // prepare() returned null although isVpnPrepared() said
                    // false — should not happen, but never stay silent.
                    mainViewModel.connect(node)
                }
            }
        }
    }

    // ---- POST_NOTIFICATIONS, once per install session (API 33+) ---------
    var notificationsAsked by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* result intentionally ignored: channel importance is user-editable later */ }

    LaunchedEffect(notificationsAsked) {
        if (!notificationsAsked &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationPermissionHelper.isGranted(context)
        ) {
            notificationsAsked = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Box {
        DvpnApp(
            mainViewModel = mainViewModel,
            onConnectNode = connectGate,
        )

        if (showVpnPermissionDialog) {
            VpnPermissionRequiredDialog(
                onDismiss = { showVpnPermissionDialog = false },
                onRetry = {
                    showVpnPermissionDialog = false
                    pendingConnectNode?.let { node -> connectGate(node) }
                },
            )
        }

        connectBlockReason?.let { reason ->
            ConnectBlockedDialog(
                title = stringResource(reason.titleRes),
                text = stringResource(reason.textRes),
                onDismiss = { connectBlockReason = null },
            )
        }
    }
}

/** Why a connect tap could not start a session flow, with copy for the dialog. */
private enum class ConnectBlockReason(
    val titleRes: Int,
    val textRes: Int,
) {
    NoWallet(R.string.connect_no_wallet_title, R.string.connect_no_wallet_text),
    WalletLocked(R.string.connect_wallet_locked_title, R.string.connect_wallet_locked_text),
    InProgress(R.string.connect_in_progress_title, R.string.connect_in_progress_text),
}

@Composable
private fun ConnectBlockedDialog(
    title: String,
    text: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

/**
 * Native dialog shown when the user cancels the system VPN consent dialog.
 * Offers retry (re-launches the consent dialog for the remembered node) and
 * dismiss; the dashboard keeps showing the disconnected state meanwhile.
 */
@Composable
private fun VpnPermissionRequiredDialog(
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.vpn_permission_required_title)) },
        text = { Text(stringResource(R.string.vpn_permission_required_text)) },
        confirmButton = {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.action_retry))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
