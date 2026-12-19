# 03 — Android Native Foundation: Decentralized VPN (Sentinel / Solana)

Agent: ANDROID NATIVE. Date: 2026-12-19. Status: proposed; implements doc 01 (plan of record).
Repo: `dvpn-android` (this repository). Reference: local snapshot of `sentinel-dvpn-app-android`.
All versions verified 2026-12-19 against Maven Central / Google Maven (HTTP-checked).

**Package id: keep `network.sentinel.dvpn`** — verified free (official app is
`co.sentinel.dvpnapp`, third party `io.norselabs.dvpn`; no collision). Alternative:
`co.sentinel.dvpn` (also free). Namespaces `network.sentinel.dvpn.<module>`; debug adds `.dev`.

**WireGuard version CORRECTION (verified):** `com.wireguard.android:tunnel` has **no 0.5.x
and no 0.4.7** — releases are date-versioned `1.0.YYYYMMDD` (…20230706, **20250531**,
20251231, 20260102 on Maven Central). Doc 01 pins `1.0.20250531` (AAR bundles the
userspace `libwg-go.so` backend — verified there). The brief's "0.5.1" does not exist;
fallback is `1.0.20230706` (reference-proven). Also verified: `security-crypto` **1.1.0
stable** now exists (upgrade target; alpha06 kept per brief), Turbine 1.2.0 exists (1.1.0 kept).

## 1. Version catalog (`gradle/libs.versions.toml`)

```toml
[versions]
agp = "8.5.2"                        # verified; compileSdk 35 needs suppress flag (§8) or AGP 8.6.1
kotlin = "2.0.20"                    # verified; Compose compiler ships with Kotlin 2.x
ksp = "2.0.20-1.0.25"                # verified KSP release matching Kotlin 2.0.20
minSdk = "26"
compileSdk = "35"
targetSdk = "35"
jvm = "17"
coreKtx = "1.13.1"
activityCompose = "1.9.2"
lifecycle = "2.8.6"
navigationCompose = "2.8.1"
composeBom = "2024.09.03"
hiltNavigationCompose = "1.2.0"
datastore = "1.1.1"
securityCrypto = "1.1.0-alpha06"     # verified; 1.1.0 stable exists — upgrade target
biometric = "1.1.0"
hilt = "2.52"
coroutines = "1.8.1"
okhttp = "4.12.0"
retrofit = "2.11.0"
kotlinxSerializationJson = "1.7.3"
wireguardTunnel = "1.0.20250531"     # date-versioned; NO 0.5.x exists (verified above)
bouncycastle = "1.78.1"
timber = "5.0.1"
slf4jAndroid = "1.7.36"              # wireguard tunnel logs via slf4j-api
junit = "4.13.2"
robolectric = "4.13"
mockwebserver = "4.12.0"
turbine = "1.1.0"                    # 1.2.0 exists; 1.1.0 per brief
truth = "1.4.4"
espresso = "3.6.1"
androidxTestRunner = "1.6.1"
androidxTestExtJunit = "1.2.1"
room = "2.6.1"                       # declared, NOT wired — justification §1.1

[libraries]
androidx-core-ktx = { module = "androidx.core:core-ktx", version.ref = "coreKtx" }
androidx-activity-compose = { module = "androidx.activity:activity-compose", version.ref = "activityCompose" }
androidx-lifecycle-runtime-compose = { module = "androidx.lifecycle:lifecycle-runtime-compose", version.ref = "lifecycle" }
androidx-lifecycle-viewmodel-compose = { module = "androidx.lifecycle:lifecycle-viewmodel-compose", version.ref = "lifecycle" }
androidx-lifecycle-service = { module = "androidx.lifecycle:lifecycle-service", version.ref = "lifecycle" }
androidx-navigation-compose = { module = "androidx.navigation:navigation-compose", version.ref = "navigationCompose" }
compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
compose-ui = { module = "androidx.compose.ui:ui" }
compose-ui-tooling = { module = "androidx.compose.ui:ui-tooling" }
compose-ui-tooling-preview = { module = "androidx.compose.ui:ui-tooling-preview" }
compose-material3 = { module = "androidx.compose.material3:material3" }
hilt-android = { module = "com.google.dagger:hilt-android", version.ref = "hilt" }
hilt-compiler = { module = "com.google.dagger:hilt-android-compiler", version.ref = "hilt" }
hilt-navigation-compose = { module = "androidx.hilt:hilt-navigation-compose", version.ref = "hiltNavigationCompose" }
hilt-testing = { module = "com.google.dagger:hilt-android-testing", version.ref = "hilt" }
javax-inject = { module = "javax.inject:javax.inject", version = "1" }   # pure-JVM @Inject (§3)
datastore-preferences = { module = "androidx.datastore:datastore-preferences", version.ref = "datastore" }
security-crypto = { module = "androidx.security:security-crypto", version.ref = "securityCrypto" }
biometric = { module = "androidx.biometric:biometric", version.ref = "biometric" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
okhttp-logging = { module = "com.squareup.okhttp3:logging-interceptor", version.ref = "okhttp" }
mockwebserver = { module = "com.squareup.okhttp3:mockwebserver", version.ref = "mockwebserver" }
retrofit = { module = "com.squareup.retrofit2:retrofit", version.ref = "retrofit" }
retrofit-kotlinx-serialization = { module = "com.squareup.retrofit2:converter-kotlinx-serialization", version.ref = "retrofit" }
kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "kotlinxSerializationJson" }
coroutines-core = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "coroutines" }
coroutines-android = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-android", version.ref = "coroutines" }
coroutines-test = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-test", version.ref = "coroutines" }
wireguard-tunnel = { module = "com.wireguard.android:tunnel", version.ref = "wireguardTunnel" }
bouncycastle = { module = "org.bouncycastle:bcprov-jdk18on", version.ref = "bouncycastle" }
timber = { module = "com.jakewharton.timber:timber", version.ref = "timber" }
slf4j-android = { module = "org.slf4j:slf4j-android", version.ref = "slf4jAndroid" }
junit = { module = "junit:junit", version.ref = "junit" }
robolectric = { module = "org.robolectric:robolectric", version.ref = "robolectric" }
turbine = { module = "app.cash.turbine:turbine", version.ref = "turbine" }
truth = { module = "com.google.truth:truth", version.ref = "truth" }
androidx-test-runner = { module = "androidx.test:runner", version.ref = "androidxTestRunner" }
androidx-test-ext-junit = { module = "androidx.test.ext:junit", version.ref = "androidxTestExtJunit" }
androidx-test-espresso-core = { module = "androidx.test.espresso:espresso-core", version.ref = "espresso" }
compose-ui-test-junit4 = { module = "androidx.compose.ui:ui-test-junit4" }     # version from BOM
compose-ui-test-manifest = { module = "androidx.compose.ui:ui-test-manifest" } # version from BOM

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
android-library = { id = "com.android.library", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }  # REQUIRED with Kotlin 2.x
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
hilt = { id = "com.google.dagger.hilt.android", version.ref = "hilt" }

[bundles]
compose = ["compose-ui", "compose-ui-tooling-preview", "compose-material3",
    "androidx-activity-compose", "androidx-lifecycle-runtime-compose",
    "androidx-lifecycle-viewmodel-compose"]
compose-debug = ["compose-ui-tooling", "compose-ui-test-manifest"]
coroutines = ["coroutines-core", "coroutines-android"]
network = ["okhttp", "okhttp-logging", "retrofit", "retrofit-kotlinx-serialization", "kotlinx-serialization-json"]
unit-test = ["junit", "coroutines-test", "turbine", "truth", "mockwebserver"]
android-test = ["androidx-test-runner", "androidx-test-ext-junit", "androidx-test-espresso-core", "compose-ui-test-junit4"]
```

### 1.1 Room 2.6.1 — DECISION: not used in v1 (catalog entry kept only)

All persisted state (settings, selected env, wallet metadata, session recovery blob) is
small, key-addressed, read-at-startup → DataStore Preferences covers it with zero
annotation processors. Node/tx lists re-derive from chain queries (`getProgramAccounts`,
`getSignaturesForAddress`) like the reference's `FetchNodeInfo` fan-out — no offline-first
requirement. Secrets never touch DataStore/Room: `:core:wallet` uses
EncryptedSharedPreferences (AES256_GCM MasterKey, port of reference `SecureStorage`). If
v2 needs an offline node cache, wire Room 2.6.1 into `:core:sentinel` only. **Truth 1.4.4
over kotlin-test**: byte-exact diffs are decisive for Borsh round-trip tests (doc 02 §1.1);
Truth is pure-JVM so `:core:solana` uses it on host. **KSP, not kapt** (Hilt 2.52 has full
KSP support); `ksp.useKSP2=false` (Hilt+KSP2 issues).

## 2. `settings.gradle.kts`

```kotlin
pluginManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("com\\.google.*"); includeGroupByRegex("androidx.*") } }
        mavenCentral(); gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)   // port of reference
    repositories { google(); mavenCentral() }
    // NO private nexus, NO flatDir v2ray AAR (discarded per doc 01 §1.3)
}
rootProject.name = "dvpn-android"
include(":app", ":core:solana", ":core:sentinel", ":core:vpn", ":core:wallet")
```

`gradle.properties`: `org.gradle.parallel=true`, `org.gradle.caching=true`,
`android.useAndroidX=true`, `android.nonTransitiveRClass=true` (reference had it),
`ksp.useKSP2=false`, `android.suppressUnsupportedCompileSdk=35` (AGP 8.5.2 vs compileSdk
35, §8). Wrapper: Gradle 8.9 (AGP 8.5 requires 8.7+).

## 3. Per-module `build.gradle.kts`**`:core:solana` — DECISION: pure JVM, `kotlin("jvm")`.** The `android.util.Base64` concern
is void: minSdk 26 means `java.util.Base64` (API 26+) exists on every device. The module
needs only base58 (hand-written), base64 (java.util), hex (hand-written), BouncyCastle
ed25519 (pure JVM), OkHttp JSON-RPC, Borsh/PDA math — zero Android APIs. Payoff: host-JVM
JUnit tests in milliseconds, no Robolectric (doc 01's stated win). It exposes
`javax.inject` `@Inject` constructors so Hilt modules consume it without a Hilt dep.

```kotlin
// core/solana/build.gradle.kts
plugins { alias(libs.plugins.kotlin.jvm); alias(libs.plugins.kotlin.serialization) }
kotlin { jvmToolchain(17) }
dependencies {
    api(libs.kotlinx.serialization.json); api(libs.coroutines.core); api(libs.javax.inject)
    implementation(libs.okhttp); implementation(libs.bouncycastle)
    testImplementation(libs.bundles.unit.test)
}
```

**`:core:sentinel` / `:core:vpn` / `:core:wallet` — Android libraries** (shared template):

```kotlin
// core/<name>/build.gradle.kts
plugins {
    alias(libs.plugins.android.library); alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp); alias(libs.plugins.hilt)      // kotlin-compose NOT applied here
}
android {
    namespace = "network.sentinel.dvpn.<name>"
    compileSdk = 35
    defaultConfig { minSdk = 26; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests { isIncludeAndroidResources = true } }   // Robolectric
}
dependencies {
    api(project(":core:solana"))                 // sentinel & wallet; vpn has NO solana dep
    implementation(libs.bundles.coroutines); implementation(libs.bundles.network)
    implementation(libs.datastore.preferences)
    implementation(libs.hilt.android); ksp(libs.hilt.compiler)
    testImplementation(libs.bundles.unit.test); testImplementation(libs.robolectric)
}
```

Module deltas — `:core:sentinel`: full template (Retrofit NodeApi). `:core:vpn`:
+`wireguard-tunnel`, `slf4j-android`, `androidx-lifecycle-service`; its `:core:sentinel`
dependency is **models-only** (doc 01 §2.2 module-graph check). `:core:wallet`: swap
network bundle for `security-crypto`, `biometric`, `bouncycastle` (BIP39 → ed25519).
`kotlin.plugin.compose` is applied ONLY in `:app`.

```kotlin
// app/build.gradle.kts — key parts (plugins: android-application, kotlin-android,
// kotlin-compose, kotlin-serialization, ksp, hilt)
android {
    namespace = "network.sentinel.dvpn"; compileSdk = 35
    defaultConfig {
        applicationId = "network.sentinel.dvpn"; minSdk = 26; targetSdk = 35
        testInstrumentationRunner = "network.sentinel.dvpn.HiltTestRunner"
        resourceConfigurations += listOf("en")
    }
    buildTypes {
        debug { applicationIdSuffix = ".dev" }
        release { isMinifyEnabled = true; isShrinkResources = true
                  proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"; jniLibs.useLegacyPackaging = false }
}
dependencies {
    implementation(project(":core:solana")); implementation(project(":core:sentinel"))
    implementation(project(":core:vpn")); implementation(project(":core:wallet"))
    implementation(platform(libs.compose.bom)); implementation(libs.bundles.compose)
    debugImplementation(libs.bundles.compose.debug)
    implementation(libs.androidx.navigation.compose); implementation(libs.androidx.core.ktx)
    implementation(libs.hilt.navigation.compose); implementation(libs.bundles.coroutines)
    implementation(libs.hilt.android); ksp(libs.hilt.compiler)
    androidTestImplementation(libs.bundles.android.test); androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.hilt.testing); kspAndroidTest(libs.hilt.compiler)
}
```

Documented alternative: AGP 8.6.1 (verified on Google Maven) supports compileSdk 35
natively and drops the suppress flag; the brief's 8.5.2 is honored above.

## 4. `AndroidManifest.xml` (:app)

API 34+ research (verified against ics-openvpn and eduVPN manifests): VPN apps use
`foregroundServiceType="specialUse"` + `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="vpn"/>`,
with a Play declaration form at submission. **`systemExempted` is wrong** — restricted to
device-policy/telephony apps; Play rejects VPN apps for it (one was rejected and migrated
to specialUse). `FOREGROUND_SERVICE_SPECIAL_USE` is the API 34+ permission;
`POST_NOTIFICATIONS` is runtime on 33+ (without it the FGS notification is silently
dropped; service still runs).

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.USE_BIOMETRIC" />
    <application android:name=".DvpnApplication" android:allowBackup="false"
        android:icon="@mipmap/ic_launcher" android:label="@string/app_name"
        android:enableOnBackInvokedCallback="true" android:theme="@style/Theme.DVPN">
        <activity android:name=".MainActivity" android:exported="true"
            android:launchMode="singleTask" android:windowSoftInputMode="adjustResize"
            android:theme="@style/Theme.DVPN">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        <service android:name="network.sentinel.dvpn.vpn.DvpnVpnService"
            android:exported="false" android:permission="android.permission.BIND_VPN_SERVICE"
            android:foregroundServiceType="specialUse">
            <intent-filter><action android:name="android.net.VpnService" /></intent-filter>
            <property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="vpn" />
        </service>
    </application>
</manifest>
```

Rules: `exported` explicit everywhere (mandatory API 31+); services `exported=false` — the
system binds via `BIND_VPN_SERVICE`, not export. `allowBackup=false` (reference parity;
wallet secrets never enter auto-backup). `singleTask` so notification taps reuse the task.
The WireGuard `GoBackend$VpnService` declaration arrives via manifest merger from the tunnel
AAR itself (verified: its manifest declares it with `BIND_VPN_SERVICE` + intent filter).

## 5. App architecture — single-Activity Compose, Hilt across modules

Single Activity; every screen is a composable destination; one ViewModel per screen
exposing `StateFlow<UiState>`; repositories live in core modules, Hilt-bound there.
Type-safe routes (Navigation-Compose 2.8.x + kotlinx.serialization):

```kotlin
@Serializable object DashboardRoute; @Serializable object NodesRoute
@Serializable data class NodeDetailRoute(val pda: String)   // base58 node account PDA
@Serializable object WalletRoute; @Serializable object TransactionsRoute
@Serializable object SettingsRoute; @Serializable object LogsRoute

@Composable
fun DvpnNavHost(nav: NavHostController) = NavHost(nav, startDestination = DashboardRoute) {
    composable<DashboardRoute> { DashboardScreen(...) }
    composable<NodesRoute> { NodesScreen(onNodeClick = { nav.navigate(NodeDetailRoute(it)) }) }
    composable<NodeDetailRoute> { e -> NodeDetailScreen(e.toRoute<NodeDetailRoute>().pda) }
    // WalletRoute, TransactionsRoute, SettingsRoute, LogsRoute — same composable<> pattern
}
```

```kotlin
@HiltViewModel class DashboardViewModel @Inject constructor(
    private val sessionController: SessionController,   // :core:sentinel
    private val walletRepository: WalletRepository,     // :core:wallet
    private val envRepo: EnvironmentRepository,
) : ViewModel() {
    data class UiState(val connection: SessionFsm.State = SessionFsm.State.Idle,
        val balanceDvpn: Double = 0.0, val activeNode: NodeAccount? = null)
    private val _uiState = MutableStateFlow(UiState()); val uiState = _uiState.asStateFlow()
    init { viewModelScope.launch {
        combine(sessionController.state, walletRepository.balance()) { s, b -> s to b }
            .collect { (s, b) -> _uiState.update { it.copy(connection = s, balanceDvpn = b) } } } }
    fun connect(node: NodeAccount) = viewModelScope.launch { sessionController.start(node) }
    fun disconnect() = viewModelScope.launch { sessionController.stop() }
}
```

Hilt wiring per module (`:core:solana` has NO Hilt — pure JVM, javax.inject only):

| Module | @Module | Provides |
| --- | --- | --- |
| `:app` | `AppModule` | `NotificationHelper`, app-scoped glue |
| `:core:sentinel` | `SentinelModule` | `SentinelProgram`, `NodeRepository`, `SubscriptionRepository`, `SessionController`, `NodeApiFactory` (Retrofit per node baseUrl) |
| `:core:sentinel` | `EnvironmentModule` | `EnvironmentRepository`, active `EnvironmentConfig` (§6) |
| `:core:vpn` | `VpnModule` | `TunnelManager` (GoBackend), `WgConfigStore`, `VpnController`, stats flow |
| `:core:wallet` | `WalletModule` | `SecureKeystore`, `MnemonicRepository`, `WalletRepository`, `BiometricGate` |

Cross-module rules (doc 01 §2.2): `:core:vpn` consumes sentinel **models only**; sentinel
declares the `SessionSigner` interface, wallet implements it, `:app` composes them —
sentinel and wallet never see each other. BuildConfig fields in `:app` (runtime-overridden
by §6): `DEFAULT_RPC_URL="https://api.devnet.solana.com"`, `DEFAULT_WS_URL="wss://api.devnet.solana.com"`,
`DVPN_PROGRAM_ID="J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs"`,
`DVPN_MINT="Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa"` (devnet facts from doc 02),
`DEBUG_ENV_SWITCHER` (true in debug / false in release — hides the env picker).

## 6. Network / environment switching

```kotlin
data class EnvironmentConfig(
    val name: String, val chainId: String,          // "Devnet"/"solana:devnet"
    val rpcUrl: String, val wsUrl: String?,         // wsUrl nullable — WS optional in v1
    val programId: String, val mint: String,        // dVPN Anchor program + DVPN mint
    val explorerUrl: String, val currencyLabel: String,
)
object Environments {
    val DEVNET = EnvironmentConfig("Devnet", "solana:devnet",
        "https://api.devnet.solana.com", "wss://api.devnet.solana.com",
        "J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs",   // doc 02 devnet program
        "Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa",   // doc 02 devnet mint
        "https://explorer.solana.com", "DVPN")
    val MAINNET = EnvironmentConfig("Mainnet-Beta", "solana:mainnet",
        "https://api.mainnet-beta.solana.com", "wss://api.mainnet-beta.solana.com",
        "PLACEHOLDER_MAINNET_PROGRAM",                    // TODO(M5): Sentinel has NOT
        "PLACEHOLDER_MAINNET_MINT",                       // published mainnet ids — no guessing
        "https://explorer.solana.com", "DVPN")
    val ALL = listOf(DEVNET, MAINNET)
}

class EnvironmentRepository @Inject constructor(private val ds: EnvironmentDataStore) {
    val active: Flow<EnvironmentConfig> = ds.selected.map { n -> ALL.first { it.name == n } }
    suspend fun set(env: EnvironmentConfig) { require(env in ALL); ds.persist(env.name) }
    fun txUrl(env: EnvironmentConfig, sig: String) = "${env.explorerUrl}/tx/$sig?cluster=" +
        if (env.chainId.endsWith("devnet")) "devnet" else "mainnet"
}
// EnvironmentDataStore: preferencesDataStore("environment"), stringPreferencesKey("selected_env"),
// default Environments.DEVNET.name — plain Preferences DataStore, no secrets inside.
```

**Cross-network guard (StrictMode-style).** Every submission funnels through one
`TransactionSubmitter` in `:core:sentinel`, which asserts each program id in the tx belongs
to the active environment before signing/broadcast:

```kotlin
class TransactionSubmitter @Inject constructor(
    private val rpc: SolanaRpc, private val envRepo: EnvironmentRepository) {
    suspend fun submit(tx: Transaction): Result<String> {
        val env = envRepo.active.first()
        val foreign = tx.message.accountKeys.mapNotNull { it.executableProgramId() }
            .filterNot { it.toBase58() == env.programId || it.isSystemProgram() }
        check(foreign.isEmpty()) { "Refusing: programs $foreign not owned by ${env.name}" }
        return rpc.sendTransaction(tx)   // preflight simulate; Result-wrapped errors
    }
}
```

Wallet/ATA/node account derivation reads the same `active` flow, so the guard plus
single-source account derivation closes the cross-env bug class (devnet wallet signing a
mainnet-program tx — classic funds-loss after an env switch).

## 7. Lifecycle — VPN service survival & recovery

**No WorkManager for the VPN** — VpnService is the correct long-running primitive (always-on
support, Doze exemption while established; WorkManager's 15-min periodicity is wrong for a
tunnel). `START_STICKY` + persisted session state covers process death:

```kotlin
@AndroidEntryPoint
class DvpnVpnService : VpnService() {
    @Inject lateinit var tunnelManager: TunnelManager        // :core:vpn
    @Inject lateinit var sessionStore: SessionStateDataStore // recovery blob, below
    override fun onCreate() { super.onCreate(); startAsForeground() }  // within 5s window

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {                       // system restart after process death
            serviceScope.launch { restoreAfterProcessDeath() }
            return START_STICKY
        }
        when (intent.action) {
            ACTION_UP   -> serviceScope.launch { handleConnect(intent) }
            ACTION_DOWN -> { stopTunnel(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
        return START_STICKY
    }
    override fun onRevoke() { serviceScope.launch { tunnelManager.teardown(); sessionStore.clear() }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }   // user revoked / other VPN won
    override fun onTimeout(startId: Int, fgsType: Int) { /* not expected for specialUse */ }
}

@Serializable data class SessionState(        // persisted to DataStore for recovery
    val fsm: String, val nodeId: String?, val nodeEndpoint: String?,
    val sessionId: String?, val tunnelName: String?, val envName: String, val updatedAtUnix: Long)
```

1. **Two-service split (verified in GoBackend source):** the tunnel AAR's
   `GoBackend$VpnService` is started by the library via plain `startService()` and never
   calls `startForeground` — it only holds the TUN fd. Our `DvpnVpnService` is the
   specialUse FGS wrapper keeping the process alive + notification; without it, API 34+
   kills the app once MainActivity leaves the foreground.
2. **Process death**: null-intent restart → read `SessionState`; if `fsm=="Connected"`
   re-establish the tunnel from the persisted `.conf` (WgConfigStore) and re-attach
   on-chain keepalives (SessionFsm reconcile, doc 01 §2.1).
3. **Always-on VPN**: system restarts the service; detect like GoBackend
   (`intent?.component == null` or foreign package) and restore; `GoBackend
   .setAlwaysOnCallback` + `restoreOnBoot` preference (port of reference logic).
4. **Biometric points** (androidx.biometric 1.1.0, `BiometricGate` in `:core:wallet`,
   never inside the service): (a) wallet-unlock gate before sign/connect when enabled;
   (b) optional cold-start app lock (off by default); (c) seed-phrase reveal always
   requires biometric or device credential.

## 8. Compatibility matrix (API 26–35)

| API | Feature | Guard / fallback |
| --- | --- | --- |
| 26 (min) | `java.util.Base64` in `:core:solana` | none — API 26 baseline; this is why the module can be pure JVM |
| 26 (min) | Notification channels | none — channels exist since API 26 |
| 23+ lib / 28 | EncryptedSharedPreferences + Keystore AES-GCM MasterKey / Strongbox | crypto is API 23+; Strongbox `setIsStrongBoxBacked` only if `SDK_INT >= 28 && hasStrongbox()`, silent fallback to regular Keystore |
| 28 | BiometricPrompt (androidx.biometric 1.1.0) | lib falls back to `FingerprintManager` below 28 and to device credential (PIN) without biometric hardware; gate via `BiometricManager.canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)` |
| 29 | `NetworkCallback` kill-switch (default network lost → teardown) | guarded; below 29 falls back to connectivity checks at connect attempts only (no passive kill-switch pre-29) |
| 31 | `PendingIntent.FLAG_IMMUTABLE`, explicit `exported`, `dataExtractionRules` | immutable flags always (valid since 23); `exported` always explicit; extraction rules behind `tools:targetApi="31"` |
| 33 | `POST_NOTIFICATIONS` runtime permission; predictive back | request via `rememberLauncherForActivityResult` before first connect; FGS still runs if denied (notification dropped). `enableOnBackInvokedCallback` opt-in; Compose `BackHandler` unchanged below 33 |
| 34 | FGS type mandatory → `specialUse` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE="vpn"`; `FOREGROUND_SERVICE_SPECIAL_USE` | declared unconditionally (ignored below 34); Play declaration form required at submission; `systemExempted` rejected for VPN apps (researched, §4) |
| 35 | compileSdk/targetSdk 35 | AGP 8.5.2 → `android.suppressUnsupportedCompileSdk=35`, or AGP 8.6.1 (recommended §3); no API-35-only runtime features used |

## 9. ProGuard / R8

```properties
# app/proguard-rules.pro — release only (debug unminified); R8 fullMode kept ON
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
# kotlinx.serialization (Retrofit converter resolves serializers reflectively)
-keepclassmembers class network.sentinel.dvpn.**$$serializer { *; }
-keepclasseswithmembers class network.sentinel.dvpn.** { kotlinx.serialization.KSerializer serializer(...); }
# Retrofit generic signatures + suspend support
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>
-dontwarn retrofit2.KotlinExtensions*
-dontwarn okhttp3.internal.platform.**
-dontwarn javax.annotation.**
-dontwarn kotlin.Unit
# WireGuard tunnel — AAR ships consumer rules; keep defensively (Config.parse paths)
-keep class com.wireguard.** { *; }
-dontwarn com.wireguard.**
# BouncyCastle ed25519 (solana + wallet) — reflective JCA provider registration
-keep class org.bouncycastle.jcajce.provider.eddsa.** { *; }
-keep class org.bouncycastle.crypto.params.** { *; }
-dontwarn org.bouncycastle.**
# Readable stack traces for address-bearing exceptions/logs
-keepnames class network.sentinel.dvpn.solana.model.Pubkey
```

Minify config: release only (`isMinifyEnabled = true`, `isShrinkResources = true`), debug
unminified. Rules are written for R8 fullMode (AGP 8.x default) — no blanket
`-keep class **` except WireGuard/BouncyCastle (reflective-heavy). Resource shrinking is
safe: Compose resources are code-referenced (`stringResource`), and
`resourceConfigurations += "en"` strips other locales. CI: R8 release build + devnet
connect smoke test (crypto/serialization R8 failures are runtime-only) and assert
`libwg-go.so` survives packaging (`jniLibs.useLegacyPackaging=false`).
