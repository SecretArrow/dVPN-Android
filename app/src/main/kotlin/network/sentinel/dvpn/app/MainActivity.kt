package network.sentinel.dvpn.app

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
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
 *     connect resumes automatically on grant. Cancelling the dialog shows
 *     the "VPN permission is required" snackbar.
 *
 *  2. **POST_NOTIFICATIONS** (API 33+) — requested once on first launch of
 *     the activity, guarded by a [rememberSaveable] flag so rotation never
 *     re-prompts; Android itself suppresses the dialog after two denials.
 *
 * The [DvpnApp] scaffold (bottom navigation + NavHost) is nested inside the
 * activity-level scaffold so permission snackbars float above every tab.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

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
 * Activity-scoped Compose root: snackbar host, VPN consent launcher, the
 * one-shot notification permission request, and the [DvpnApp] nav host.
 */
@Composable
private fun MainActivityContent(
    mainViewModel: MainViewModel,
    vpnTunnel: VpnTunnel,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Node awaiting VPN consent; connect resumes automatically on grant.
    var pendingConnectNode by remember { mutableStateOf<NodeInfo?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val node = pendingConnectNode
        pendingConnectNode = null
        when (result.resultCode) {
            Activity.RESULT_OK -> node?.let(mainViewModel::connect)
            else -> scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.vpn_permission_required))
            }
        }
    }

    /**
     * The single connect entry point used by every screen: shows the VPN
     * consent dialog when needed, then hands the node to the session.
     */
    val connectGate: (NodeInfo) -> Unit = { node ->
        if (vpnTunnel.isVpnPrepared(context)) {
            mainViewModel.connect(node)
        } else {
            pendingConnectNode = node
            vpnTunnel.vpnPermissionIntent(context)?.let { intent ->
                vpnPermissionLauncher.launch(intent)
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

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            DvpnApp(
                mainViewModel = mainViewModel,
                onConnectNode = connectGate,
            )
        }
    }
}
