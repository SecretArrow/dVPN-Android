# Sentinel dVPN — R8/ProGuard rules.

# --- Kotlin serialization -------------------------------------------------
# Keep generated serializers and their descriptors; the node REST API and
# Solana RPC payloads are decoded via kotlinx.serialization.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class network.sentinel.dvpn.**$$serializer { *; }
-keepclassmembers class network.sentinel.dvpn.** { *** Companion; }
-keepclasseswithmembers class network.sentinel.dvpn.** { kotlinx.serialization.KSerializer serializer(...); }

# --- OkHttp / Retrofit-style plumbing ------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepattributes Signature, Exceptions
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * { @retrofit2.http.* <methods>; }
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn retrofit2.**

# --- WireGuard tunnel library ---------------------------------------------
-keep class com.wireguard.** { *; }
-dontwarn com.wireguard.**

# --- BouncyCastle (Ed25519/X25519, BIP39) ---------------------------------
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# --- Hilt / javax ---------------------------------------------------------
-dontwarn javax.inject.**

# --- Timber ----------------------------------------------------------------
-dontwarn org.jacoco.**

# Keep crypto primitives referenced reflectively nowhere, but keep names for
# crash-report readability of wallet/signing code paths.
-keepnames class network.sentinel.dvpn.core.solana.crypto.** { *; }
-keepnames class network.sentinel.dvpn.core.wallet.** { *; }

# --- Tink (security-crypto) references compile-only error-prone annotations
# that are not on the runtime classpath; they carry no bytecode semantics.
-dontwarn com.google.errorprone.annotations.**

# WorkManager persists worker CLASS NAMES in its Room DB and instantiates
# them by reflection; R8 renaming breaks them across app updates.
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class * extends androidx.work.CoroutineWorker { *; }
