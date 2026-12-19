# Pull Request

## Checklist

- [ ] Unit tests pass (`./gradlew test`) and new code has test coverage
- [ ] No placeholder tokens (`TODO()`, `FIXME`, `STOPSHIP`, "not yet implemented") — `bash scripts/ci_validate.sh` is green
- [ ] Manifest changes (`app/src/main/AndroidManifest.xml`) reviewed: permissions, `DvpnVpnService` foregroundServiceType, WorkManager initializer removal
- [ ] Security review for any change touching key handling, mnemonic storage, signing, network transport, or CI secrets (see `docs/agents/07-security-audit.md`)
- [ ] No keystore, key, token, or absolute local path is committed
