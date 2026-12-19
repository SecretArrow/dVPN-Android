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
to a file on the ephemeral runner and exports it to Gradle purely through
environment variables — never command-line arguments, so secrets cannot leak
into process listings or the Gradle build scan:

```
SIGN_KEYSTORE_PATH=/home/runner/work/_temp/keystore.jks
SIGN_KEYSTORE_PASSWORD=***   (secret KEYSTORE_PASSWORD)
SIGN_KEY_ALIAS=***           (secret KEY_ALIAS)
SIGN_KEY_PASSWORD=***        (secret KEY_PASSWORD)
```

## 4. Signing configuration (as shipped)

`app/build.gradle.kts` reads those variables inside
`signingConfigs.create("release")` and switches the release build type to it
only when all four are present; local builds without the variables fall back
to the debug key so `assembleRelease` keeps working:

```kotlin
signingConfigs {
    create("release") {
        val ksPath = System.getenv("SIGN_KEYSTORE_PATH")
        // ... read the four SIGN_* variables, only assign when all present
    }
}
buildTypes {
    release {
        signingConfig = if (System.getenv("SIGN_KEYSTORE_PATH") != null)
            signingConfigs.getByName("release")
        else signingConfigs.getByName("debug")
    }
}
```

The release job additionally runs `apksigner verify --print-certs` on every
produced APK and fails the workflow if any artifact lacks a valid signature.
