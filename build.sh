#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_MAIN="$SCRIPT_DIR/app/src/main"
OUT_DIR="${OUT_DIR:-$SCRIPT_DIR/dist}"
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/orin-cleanroom-build.XXXXXX")"
trap 'rm -rf "$WORK_DIR"' EXIT

JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home 2>/dev/null || echo "$HOME/.local/share/jdk-21")}"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
D8_JAR="${D8_JAR:-$ANDROID_SDK_ROOT/r8-8.3.37.jar}"

JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
AAPT2="$ANDROID_SDK_ROOT/build-tools/34.0.0/aapt2"
ZIPALIGN="$ANDROID_SDK_ROOT/build-tools/34.0.0/zipalign"
APKSIGNER="$ANDROID_SDK_ROOT/build-tools/34.0.0/apksigner"
ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-34/android.jar"

mkdir -p "$OUT_DIR" "$WORK_DIR/compiled_res" "$WORK_DIR/gen" "$WORK_DIR/classes" "$WORK_DIR/dex"

echo "[1/5] Compiling Android resources with AAPT2..."
RES_FILES=()
while IFS= read -r -d '' f; do
  RES_FILES+=("$f")
done < <(find "$APP_MAIN/res" -type f ! -name '.DS_Store' -print0 | sort -z)

for rf in "${RES_FILES[@]}"; do
  "$AAPT2" compile "$rf" -o "$WORK_DIR/compiled_res/"
done

FLAT_FILES=()
while IFS= read -r -d '' ff; do
  FLAT_FILES+=("$ff")
done < <(find "$WORK_DIR/compiled_res" -name '*.flat' -print0 | sort -z)

"$AAPT2" link \
  -I "$ANDROID_JAR" \
  --manifest "$APP_MAIN/AndroidManifest.xml" \
  --java "$WORK_DIR/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 34 \
  -o "$WORK_DIR/base_resources.apk" \
  "${FLAT_FILES[@]}"

echo "[2/5] Compiling clean-room Java sources (JDK 21 -> bytecode target 11)..."
JAVA_SOURCES=()
while IFS= read -r -d '' jf; do
  JAVA_SOURCES+=("$jf")
done < <(find "$APP_MAIN/java" "$WORK_DIR/gen" -name '*.java' -print0 | sort -z)

"$JAVAC" \
  --release 11 \
  -classpath "$ANDROID_JAR" \
  -encoding UTF-8 \
  -Xlint:unchecked \
  -d "$WORK_DIR/classes" \
  "${JAVA_SOURCES[@]}"

echo "[3/5] Dexing classes with D8 (R8 8.3.37)..."
CLASS_FILES=()
while IFS= read -r -d '' cf; do
  CLASS_FILES+=("$cf")
done < <(find "$WORK_DIR/classes" -name '*.class' -print0 | sort -z)

"$JAVA" -cp "$D8_JAR" com.android.tools.r8.D8 \
  --release \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$WORK_DIR/dex" \
  "${CLASS_FILES[@]}"

echo "[4/5] Deterministic packaging & 4-byte zipalign..."
UNSIGNED_UNALIGNED="$WORK_DIR/unaligned.apk"
APP_VERSION="${APP_VERSION:-1.5.0}"
UNSIGNED_APK="$OUT_DIR/OrinAutonomousConsole-${APP_VERSION}-unsigned.apk"

python3 - "$WORK_DIR/base_resources.apk" "$WORK_DIR/dex/classes.dex" "$UNSIGNED_UNALIGNED" <<'PY'
import sys, zipfile

base_apk, dex_path, out_apk = sys.argv[1], sys.argv[2], sys.argv[3]
FIXED_DT = (1985, 1, 1, 0, 0, 0)
UNCOMPRESSED_EXTS = (".arsc", ".png", ".jpg", ".jpeg", ".webp", ".ogg", ".mp3", ".wav")

with zipfile.ZipFile(base_apk, "r") as zin, zipfile.ZipFile(out_apk, "w") as zout:
    for name in sorted(zin.namelist()):
        data = zin.read(name)
        zi = zipfile.ZipInfo(filename=name, date_time=FIXED_DT)
        zi.create_system = 3
        zi.external_attr = 0o644 << 16
        if name.endswith(UNCOMPRESSED_EXTS):
            zi.compress_type = zipfile.ZIP_STORED
        else:
            zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, data)

    with open(dex_path, "rb") as df:
        dex_bytes = df.read()
    zi_dex = zipfile.ZipInfo(filename="classes.dex", date_time=FIXED_DT)
    zi_dex.create_system = 3
    zi_dex.external_attr = 0o644 << 16
    zi_dex.compress_type = zipfile.ZIP_DEFLATED
    zout.writestr(zi_dex, dex_bytes)
PY

rm -f "$UNSIGNED_APK"
"$ZIPALIGN" -f -p 4 "$UNSIGNED_UNALIGNED" "$UNSIGNED_APK"

if [[ -n "${SIGN_KS:-}" ]]; then
  echo "[5/5] Signing APK with external keystore ($SIGN_KS)..."
  SIGNED_APK="$OUT_DIR/OrinAutonomousConsole-${APP_VERSION}-test-signed.apk"
  rm -f "$SIGNED_APK" "$SIGNED_APK.idsig"
  JAVA_HOME="$JAVA_HOME" "$APKSIGNER" sign \
    --ks "$SIGN_KS" \
    --ks-pass "pass:${SIGN_KS_PASS:-android}" \
    --ks-key-alias "${SIGN_KEY_ALIAS:-testkey}" \
    --key-pass "pass:${SIGN_KEY_PASS:-${SIGN_KS_PASS:-android}}" \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$SIGNED_APK" \
    "$UNSIGNED_APK"
  rm -f "$SIGNED_APK.idsig"
  JAVA_HOME="$JAVA_HOME" "$APKSIGNER" verify --verbose --print-certs "$SIGNED_APK" > "$OUT_DIR/apksigner-verify.txt"
fi

echo "Build complete -> $UNSIGNED_APK"
