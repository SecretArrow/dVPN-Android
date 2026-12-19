# Release signing

The release build type in `app/build.gradle.kts` currently pins
`signingConfig = signingConfigs.getByName("debug")` so that
`./gradlew assembleRelease` works for every contributor without access to the
private upload key. CI release builds therefore produce an APK signed with the
**debug key** (named `unsigned-debugkey` in release notes) unless the GitHub
secrets below are configured. This document explains how to move to proper
CI signing without ever committing the keystore.

## 1. Generate an upload keystore

```bash
keytool -genkeypair -v \
  -keystore dvpn-upload.jks \
  -alias dvpn-upload \
  -keyalg RSA -keysize 4096 -validity 10000
```

Keep `dvpn-upload.jks` and its passwords out of the repository (`.gitignore`
already excludes `*.jks` / `*.keystore`).

## 2. Base64 it for GitHub secrets

```bash
base64 -w0 dvpn-upload.jks > dvpn-upload.jks.b64
```

## 3. Set the GitHub repository secrets

Settings → Secrets and variables → Actions:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | contents of `dvpn-upload.jks.b64` |
| `KEYSTORE_PASSWORD` | the keystore password |
| `KEY_ALIAS` | `dvpn-upload` |
| `KEY_PASSWORD` | the key password (usually same as keystore password) |

The release workflow (`.github/workflows/release.yml`) decodes `KEYSTORE_BASE64`
to a file on the runner and — once the build file consumes the properties
below — passes everything to Gradle via `-P` properties. When the secret is
absent it emits a `::notice::` and continues with the debug-key fallback so
the pipeline never breaks.

## 4. Recommended `signingConfig` snippet

Add to `app/build.gradle.kts` (inside `android { ... }`); it reads optional
Gradle properties and falls back to the debug key when they are absent:

```kotlin
val signKeystorePath: String? by project
val signKeystorePassword: String? by project
val signKeyAlias: String? by project
val signKeyPassword: String? by project

signingConfigs {
    create("release") {
        if (signKeystorePath != null) {
            storeFile = rootProject.file(signKeystorePath!!)
            storePassword = signKeystorePassword
            keyAlias = signKeyAlias
            keyPassword = signKeyPassword
        }
    }
}

buildTypes {
    release {
        // ... existing R8/shrink config ...
        signingConfig = if (signKeystorePath != null)
            signingConfigs.getByName("release")
        else signingConfigs.getByName("debug")
    }
}
```

The CI already passes `-PsignKeystorePath=... -PsignKeystorePassword=...
-PsignKeyAlias=... -PsignKeyPassword=...` when the secrets exist, so adopting
this snippet is the only change needed. (Local builds pass no properties and
keep the debug fallback.)

## 5. Security rationale

- **Never commit the keystore** or a `keystore.properties` file; the repo's
  CI validator (`scripts/ci_validate.sh`) fails on private-key material and
  `.gitignore` excludes `*.jks`.
- **CI-only decode**: the base64 secret only ever exists in the GitHub Actions
  environment, decrypted to `$RUNNER_TEMP` on the ephemeral runner, and is
  deleted with the runner.
- **Debug fallback is explicit**: artifacts produced without the secrets are
  clearly labeled `unsigned-debugkey` in the release notes, so nobody
  mistakes them for properly signed uploads.
