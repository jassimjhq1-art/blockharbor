#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?Set ANDROID_JAR to the Android 35 android.jar}"
: "${ANDROID_BUILD_TOOLS:?Set ANDROID_BUILD_TOOLS to the Android 35 build-tools directory}"
: "${BLOCKHARBOR_KEYSTORE:?Set BLOCKHARBOR_KEYSTORE to the private release PKCS12 file}"
: "${BLOCKHARBOR_STORE_PASSWORD:?Set BLOCKHARBOR_STORE_PASSWORD}"
: "${XZ_JAR:?Set XZ_JAR to org.tukaani:xz:1.10}"
out="${1:-$PWD/BlockHarbor.apk}"
case "$out" in /*) ;; *) out="$PWD/$out";; esac
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes" "$work/dex"
"$ANDROID_BUILD_TOOLS/aapt2" compile --dir res -o "$work/res.zip"
"$ANDROID_BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml \
    -A assets --auto-add-overlay -o "$work/app.apk" "$work/res.zip"
mapfile -t sources < <(find src -name '*.java' -type f | sort)
if [[ -n "${ECJ_JAR:-}" ]]; then
    java -jar "$ECJ_JAR" -source 8 -target 8 -proc:none -encoding UTF-8 \
        -bootclasspath "$ANDROID_JAR:$ANDROID_BUILD_TOOLS/core-lambda-stubs.jar" -classpath "$XZ_JAR" -d "$work/classes" "${sources[@]}"
else
    javac -source 8 -target 8 -encoding UTF-8 -bootclasspath "$ANDROID_JAR:$ANDROID_BUILD_TOOLS/core-lambda-stubs.jar" -classpath "$XZ_JAR" \
        -d "$work/classes" "${sources[@]}"
fi
mapfile -t classes < <(find "$work/classes" -name '*.class' -type f | sort)
"$ANDROID_BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 28 --output "$work/dex" "$XZ_JAR" "${classes[@]}"
(cd "$work/dex" && zip -q -0 "$work/app.apk" classes*.dex)
cp -R native "$work/lib"
(cd "$work" && zip -q -0 -r "$work/app.apk" lib)
"$ANDROID_BUILD_TOOLS/zipalign" -f 4 "$work/app.apk" "$work/aligned.apk"
"$ANDROID_BUILD_TOOLS/apksigner" sign --ks-type PKCS12 --ks "$BLOCKHARBOR_KEYSTORE" \
    --ks-key-alias blockharbor --ks-pass env:BLOCKHARBOR_STORE_PASSWORD \
    --out "$out" "$work/aligned.apk"
"$ANDROID_BUILD_TOOLS/apksigner" verify --verbose "$out"
