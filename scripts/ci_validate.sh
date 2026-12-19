#!/usr/bin/env bash
#
# scripts/ci_validate.sh — repository sanity validator for dVPN-Android.
#
# Runs structural, placeholder, manifest, fixture, catalog, path and secret
# checks against the repo. Prints one PASS/FAIL line per check and exits 1
# if anything failed. Intended for the CI "manifest-audit" job
# (.github/workflows/ci.yml) but also runnable locally: bash scripts/ci_validate.sh
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

FAILED=0
PASSED=0

pass() {
  echo "PASS: $1"
  PASSED=$((PASSED + 1))
}

fail() {
  echo "FAIL: $1"
  if [ -n "${2:-}" ]; then
    echo "      $2"
  fi
  FAILED=$((FAILED + 1))
}

# (a) All 5 modules have a build.gradle.kts
#     (gradle path -> directory on disk)
MODULES=(":app app" ":core:solana core/solana" ":core:sentinel core/sentinel" ":core:vpn core/vpn" ":core:wallet core/wallet")
MISSING_MODULES=()
for entry in "${MODULES[@]}"; do
  dir="${entry#* }"
  if [ ! -f "$dir/build.gradle.kts" ]; then
    MISSING_MODULES+=("${entry%% *}")
  fi
done
if [ "${#MISSING_MODULES[@]}" -eq 0 ]; then
  pass "(a) all 5 modules have build.gradle.kts (app, core/solana, core/sentinel, core/vpn, core/wallet)"
else
  fail "(a) module build files missing" "missing: ${MISSING_MODULES[*]}"
fi

# (b) Gradle wrapper exists: jar + scripts, gradlew executable
WRAPPER_OK=1
[ -f "gradle/wrapper/gradle-wrapper.jar" ] || { echo "      missing gradle/wrapper/gradle-wrapper.jar"; WRAPPER_OK=0; }
[ -f "gradle/wrapper/gradle-wrapper.properties" ] || { echo "      missing gradle/wrapper/gradle-wrapper.properties"; WRAPPER_OK=0; }
[ -f "gradlew" ] || { echo "      missing gradlew"; WRAPPER_OK=0; }
[ -f "gradlew.bat" ] || { echo "      missing gradlew.bat"; WRAPPER_OK=0; }
[ -x "gradlew" ] || { echo "      gradlew is not executable"; WRAPPER_OK=0; }
if [ "$WRAPPER_OK" -eq 1 ]; then
  pass "(b) gradle wrapper present (jar + properties + gradlew/gradlew.bat, gradlew executable)"
else
  fail "(b) gradle wrapper incomplete or gradlew not executable"
fi

# (c) No placeholder tokens in *.kt *.xml *.kts
#     Patterns: TODO(...) calls, TODO(), FIXME, STOPSHIP, "not yet implemented".
#     Uses git ls-files when available so build outputs are never scanned.
PLACEHOLDER_MATCHES="$( {
  git ls-files '*.kt' '*.xml' '*.kts' 2>/dev/null \
    || find . -type f \( -name '*.kt' -o -name '*.xml' -o -name '*.kts' \) \
         -not -path './.git/*' -not -path './.gradle/*' -not -path './.kotlin/*' \
         -not -path '*/build/*'
} | xargs -r grep -nE 'TODO\(|FIXME|STOPSHIP|not yet implemented' 2>/dev/null || true)"
if [ -z "$PLACEHOLDER_MATCHES" ]; then
  pass "(c) no placeholder tokens (TODO()/FIXME/STOPSHIP/not-yet-implemented) in *.kt *.xml *.kts"
else
  fail "(c) placeholder tokens found" "$(echo "$PLACEHOLDER_MATCHES" | head -n 10)"
fi

# (d) Manifest sanity
MANIFEST="app/src/main/AndroidManifest.xml"
MANIFEST_ERR=""
if [ ! -f "$MANIFEST" ]; then
  MANIFEST_ERR="missing $MANIFEST"
else
  grep -q 'DvpnVpnService' "$MANIFEST" || MANIFEST_ERR="${MANIFEST_ERR:+$MANIFEST_ERR; }no DvpnVpnService"
  grep -q 'android:foregroundServiceType="specialUse"' "$MANIFEST" || MANIFEST_ERR="${MANIFEST_ERR:+$MANIFEST_ERR; }no foregroundServiceType=specialUse"
  grep -q 'android.permission.POST_NOTIFICATIONS' "$MANIFEST" || MANIFEST_ERR="${MANIFEST_ERR:+$MANIFEST_ERR; }no POST_NOTIFICATIONS permission"
  grep -q 'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' "$MANIFEST" || MANIFEST_ERR="${MANIFEST_ERR:+$MANIFEST_ERR; }no FOREGROUND_SERVICE_SPECIAL_USE permission"
  grep -q 'androidx.work.WorkManagerInitializer' "$MANIFEST" && grep -A3 'androidx.work.WorkManagerInitializer' "$MANIFEST" | grep -q 'tools:node="remove"' \
    || MANIFEST_ERR="${MANIFEST_ERR:+$MANIFEST_ERR; }WorkManagerInitializer meta-data not removed"
fi
if [ -z "$MANIFEST_ERR" ]; then
  pass "(d) manifest: DvpnVpnService specialUse FGS + POST_NOTIFICATIONS + FOREGROUND_SERVICE_SPECIAL_USE + WorkManagerInitializer removal"
else
  fail "(d) manifest sanity" "$MANIFEST_ERR"
fi

# (e) At least one @HiltWorker class under app/src/main/kotlin.
#     Matches the annotation where it is applied (start of line, allowing
#     leading whitespace) so that KDoc/comment mentions do not false-pass.
HILT_WORKER_FILES="$(grep -rlE --include='*.kt' '^[[:space:]]*@HiltWorker' app/src/main/kotlin 2>/dev/null || true)"
if [ -n "$HILT_WORKER_FILES" ]; then
  pass "(e) @HiltWorker classes present under app/src/main/kotlin ($(echo "$HILT_WORKER_FILES" | wc -l) file(s))"
else
  fail "(e) no @HiltWorker class found under app/src/main/kotlin (keepalive/reconnect workers missing?)"
fi

# (f) settings.gradle.kts includes all 5 modules
SETTINGS_ERR=""
for inc in ':app' ':core:solana' ':core:sentinel' ':core:vpn' ':core:wallet'; do
  grep -q "include(\"$inc\")" settings.gradle.kts || SETTINGS_ERR="${SETTINGS_ERR:+$SETTINGS_ERR }missing $inc"
done
if [ -z "$SETTINGS_ERR" ]; then
  pass "(f) settings.gradle.kts includes all 5 modules"
else
  fail "(f) settings.gradle.kts module includes incomplete" "$SETTINGS_ERR"
fi

# (g) Golden test fixture exists, parses as JSON, has pda/data_base64 keys
GOLDEN="core/sentinel/src/test/resources/node_account_golden.json"
if [ ! -f "$GOLDEN" ]; then
  fail "(g) golden fixture missing" "expected $GOLDEN"
else
  GOLDEN_ERR="$(python3 - "$GOLDEN" <<'PYEOF' 2>&1 || true
import json, sys
path = sys.argv[1]
try:
    with open(path, "r", encoding="utf-8") as fh:
        doc = json.load(fh)
except Exception as exc:
    print(f"JSON parse failed: {exc}")
    raise SystemExit(1)
missing = [k for k in ("pda", "data_base64") if k not in doc]
if missing:
    print(f"missing keys: {', '.join(missing)}")
    raise SystemExit(1)
PYEOF
)"
  if [ -z "$GOLDEN_ERR" ]; then
    pass "(g) golden fixture $GOLDEN parses and has pda/data_base64 keys"
  else
    fail "(g) golden fixture invalid" "$(echo "$GOLDEN_ERR" | head -n 3)"
  fi
fi

# (h) Version catalog: every alias(libs.plugins.X) used in build files has a
#     matching [plugins] entry in gradle/libs.versions.toml.
CATALOG_ERR="$(python3 - <<'PYEOF' 2>&1 || true
import re
from pathlib import Path

root = Path(".")
if not Path("gradle/libs.versions.toml").is_file():
    print("gradle/libs.versions.toml not found")
    raise SystemExit(1)

toml = Path("gradle/libs.versions.toml").read_text(encoding="utf-8")
plugins_section = re.search(r"^\[plugins\]\s*$(.*?)(?=^\[|\Z)", toml, re.S | re.M)
defined = set()
if plugins_section:
    defined = set(re.findall(r"^([\w.-]+)\s*=", plugins_section.group(1), re.M))

# Normalize catalog accessor names: Gradle maps dashes/underscores/dots in
# TOML keys interchangeably when generating accessors, so compare on a
# canonical form with all three separators stripped.
def canon(name):
    return re.sub(r"[-_.]", "", name).lower()

defined_canon = {canon(d) for d in defined}

used = {}
for build_file in list(root.rglob("build.gradle.kts")) + [Path("settings.gradle.kts"), Path("build.gradle.kts")]:
    if "build/" in build_file.parts or ".gradle/" in build_file.parts:
        continue
    for m in re.finditer(r"libs\.plugins\.([A-Za-z0-9_.-]+)", build_file.read_text(encoding="utf-8")):
        used.setdefault(m.group(1), str(build_file))

missing = {alias: f for alias, f in used.items() if canon(alias) not in defined_canon}
if missing:
    for alias, f in sorted(missing.items()):
        print(f"alias libs.plugins.{alias} used in {f} but not defined in [plugins]")
    raise SystemExit(1)
PYEOF
)"
if [ -z "$CATALOG_ERR" ]; then
  pass "(h) version catalog: every alias(libs.plugins.*) used in build files has a [plugins] entry"
else
  fail "(h) version catalog plugin alias mismatch" "$(echo "$CATALOG_ERR" | head -n 10)"
fi

# (i) No absolute sandbox paths (/home/z) in tracked files.
#     The pattern is '/home/z/' (with trailing slash) so this script's own
#     documentation strings do not self-match.
ABS_PATH_MATCHES="$(git ls-files 2>/dev/null | grep -vF 'scripts/ci_validate.sh' | xargs -r grep -lF '/home/z/' 2>/dev/null || true)"
if [ -z "$ABS_PATH_MATCHES" ]; then
  pass "(i) no absolute /home/z paths in tracked files"
else
  fail "(i) absolute /home/z paths found in tracked files" "$(echo "$ABS_PATH_MATCHES" | head -n 10)"
fi

# (j) No secrets (GitHub tokens, AWS key ids, private keys) in tracked files
SECRET_MATCHES="$(git ls-files 2>/dev/null | xargs -r grep -lE 'ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY' 2>/dev/null || true)"
if [ -z "$SECRET_MATCHES" ]; then
  pass "(j) no secret material (tokens / AWS key ids / private keys) in tracked files"
else
  fail "(j) possible secret material found" "$(echo "$SECRET_MATCHES" | head -n 10)"
fi

echo
if [ "$FAILED" -eq 0 ]; then
  echo "VALIDATION PASSED: $PASSED checks"
  exit 0
else
  echo "VALIDATION FAILED: $FAILED check(s) failed, $PASSED passed"
  exit 1
fi
