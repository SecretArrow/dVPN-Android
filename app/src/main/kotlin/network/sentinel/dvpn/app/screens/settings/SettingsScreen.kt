package network.sentinel.dvpn.app.screens.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import network.sentinel.dvpn.app.BuildConfig
import network.sentinel.dvpn.app.R
import network.sentinel.dvpn.app.system.BatteryOptimizationHelper
import network.sentinel.dvpn.app.system.NotificationPermissionHelper
import network.sentinel.dvpn.app.ui.common.util.Formats
import network.sentinel.dvpn.core.sentinel.environment.Environments

/**
 * Escrow slider bounds and step, in on-chain base units of the Devnet DVPN
 * mint (Token-2022, 1e-6 DVPN per base unit).
 */
private const val ESCROW_MIN_BASE_UNITS = 100_000uL   // 0.1 DVPN
private const val ESCROW_MAX_BASE_UNITS = 1_000_000uL // 1.0 DVPN
private const val ESCROW_STEP_BASE_UNITS = 100_000uL  // 0.1 DVPN

/**
 * Settings tab: network environment (Devnet enabled, Mainnet gated off),
 * escrow deposit slider, DNS editor, auto-reconnect + kill-switch toggles,
 * notification permission row, battery optimization row and the app version.
 */
@Composable
fun SettingsScreen(
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_title),
            style = MaterialTheme.typography.headlineMedium,
        )

        if (settings == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator()
            }
        } else {
            val current = settings!!

            // ---- Network environment ----------------------------------
            SettingsSection(title = stringResource(R.string.settings_env_title)) {
                EnvironmentRow(
                    name = Environments.DEVNET.displayName,
                    selected = true,
                    enabled = true,
                )
                EnvironmentRow(
                    name = stringResource(R.string.settings_env_mainnet),
                    selected = false,
                    enabled = false,
                    infoText = stringResource(R.string.settings_env_mainnet_note),
                )
            }

            // ---- Escrow deposit ---------------------------------------
            SettingsSection(title = stringResource(R.string.settings_escrow_title)) {
                val value = current.escrowDepositBaseUnits
                    .coerceIn(ESCROW_MIN_BASE_UNITS, ESCROW_MAX_BASE_UNITS)
                Text(
                    text = stringResource(
                        R.string.settings_escrow_value,
                        Formats.dvpnNumber(value),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Slider(
                    value = (value - ESCROW_MIN_BASE_UNITS).toFloat(),
                    onValueChange = { raw ->
                        val steps = (raw / ESCROW_STEP_BASE_UNITS.toFloat())
                            .toInt()
                            .coerceIn(0, 9)
                        settingsViewModel.setEscrowDepositBaseUnits(
                            ESCROW_MIN_BASE_UNITS + steps.toULong() * ESCROW_STEP_BASE_UNITS,
                        )
                    },
                    valueRange = 0f..(ESCROW_MAX_BASE_UNITS - ESCROW_MIN_BASE_UNITS).toFloat(),
                    steps = 8,
                )
                Text(
                    text = stringResource(R.string.settings_escrow_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ---- DNS servers ------------------------------------------
            SettingsSection(title = stringResource(R.string.settings_dns_title)) {
                var dnsText by rememberSaveable(current.dnsServers) {
                    mutableStateOf(current.dnsServers.joinToString(", "))
                }
                var dnsError by rememberSaveable { mutableStateOf<String?>(null) }
                OutlinedTextField(
                    value = dnsText,
                    onValueChange = {
                        dnsText = it
                        dnsError = null
                    },
                    label = { Text(stringResource(R.string.settings_dns_label)) },
                    supportingText = {
                        Text(dnsError ?: stringResource(R.string.settings_dns_hint))
                    },
                    isError = dnsError != null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val servers = dnsText.split(',', ';')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        val invalid = servers.filterNot { isValidIp(it) }
                        if (servers.isEmpty()) {
                            dnsError = context.getString(R.string.settings_dns_invalid)
                        } else if (invalid.isNotEmpty()) {
                            dnsError = context.getString(R.string.settings_dns_invalid)
                        } else {
                            settingsViewModel.setDnsServers(servers)
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_dns_save))
                }
            }

            // ---- Toggles -----------------------------------------------
            SettingsSection(title = stringResource(R.string.settings_behavior_title)) {
                ToggleRow(
                    title = stringResource(R.string.settings_auto_reconnect),
                    subtitle = stringResource(R.string.settings_auto_reconnect_hint),
                    checked = current.autoReconnect,
                    onCheckedChange = settingsViewModel::setAutoReconnect,
                )
                ToggleRow(
                    title = stringResource(R.string.settings_kill_switch),
                    subtitle = stringResource(R.string.settings_kill_switch_hint),
                    checked = current.killSwitch,
                    onCheckedChange = settingsViewModel::setKillSwitch,
                )
            }

            // ---- Notifications permission ------------------------------
            SettingsSection(title = stringResource(R.string.settings_permissions_title)) {
                var notifGranted by remember {
                    mutableStateOf(NotificationPermissionHelper.isGranted(context))
                }
                val notifLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted -> notifGranted = granted }

                PermissionRow(
                    icon = { tint ->
                        Icon(
                            imageVector = Icons.Filled.Notifications,
                            contentDescription = null,
                            tint = tint,
                        )
                    },
                    title = stringResource(R.string.settings_notifications),
                    subtitle = if (notifGranted) {
                        stringResource(R.string.settings_notifications_granted)
                    } else {
                        stringResource(R.string.settings_notifications_denied)
                    },
                    granted = notifGranted,
                    actionLabel = stringResource(R.string.action_request),
                    onAction = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            // Pre-13 notifications are granted at install time.
                            notifGranted = true
                        }
                    },
                )

                // ---- Battery optimization ------------------------------
                var batteryExempt by remember {
                    mutableStateOf(BatteryOptimizationHelper.isIgnoringOptimizations(context))
                }
                val batteryLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) {
                    batteryExempt = BatteryOptimizationHelper.isIgnoringOptimizations(context)
                }
                PermissionRow(
                    icon = { tint ->
                        Icon(
                            imageVector = Icons.Filled.BatteryFull,
                            contentDescription = null,
                            tint = tint,
                        )
                    },
                    title = stringResource(R.string.settings_battery),
                    subtitle = if (batteryExempt) {
                        stringResource(R.string.settings_battery_exempt)
                    } else {
                        stringResource(R.string.settings_battery_optimized)
                    },
                    granted = batteryExempt,
                    actionLabel = stringResource(R.string.settings_battery_allow),
                    onAction = {
                        val intent = BatteryOptimizationHelper.requestExemptionIntent(context)
                        if (intent != null) {
                            batteryLauncher.launch(intent)
                        } else {
                            // Fallback: open the global battery settings page.
                            context.startActivity(
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                            )
                        }
                    },
                )
                if (!batteryExempt) {
                    TextButton(
                        onClick = settingsViewModel::setBatteryExemptionAsked,
                    ) {
                        Text(stringResource(R.string.settings_battery_not_now))
                    }
                }
            }

            // ---- About -------------------------------------------------
            SettingsSection(title = stringResource(R.string.settings_about_title)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_version),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = BuildConfig.VERSION_NAME,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Titled card grouping related settings rows. */
@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

/** Devnet/Mainnet selector row; Mainnet is disabled until the program ships. */
@Composable
private fun EnvironmentRow(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    infoText: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.settings_env_selected),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (infoText != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Switch row with title + explanatory subtitle. */
@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Status row for a system permission with a request button when missing. */
@Composable
private fun PermissionRow(
    icon: @Composable (androidx.compose.ui.graphics.Color) -> Unit,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon(
            if (granted) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!granted) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}

/** Loose IPv4/IPv6 literal check; hostnames are rejected on purpose. */
private fun isValidIp(candidate: String): Boolean {
    val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    ipv4.matchEntire(candidate)?.let { match ->
        return match.groupValues.drop(1).all { it.toInt() in 0..255 }
    }
    return candidate.contains(':') && candidate.matches(Regex("""^[0-9A-Fa-f:.]+$"""))
}
