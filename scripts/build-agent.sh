#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/agent-env.sh"
cd "$ROOT"
mkdir -p "$LIMCORE_STATE"
case "${1:-android}" in
    android)
        ./gradlew --no-daemon --max-workers=3 -Plimcore.android=true :app:assembleRelease :app:lintRelease :app:testReleaseUnitTest :shared:test
        APK="$ROOT/app/build/outputs/apk/release/app-release.apk"
        [[ $(find app/build/outputs/apk/release -name '*.apk' | wc -l) == 1 ]]
        for abi in arm64-v8a armeabi-v7a x86_64; do
            unzip -Z1 "$APK" > "$LIMCORE_STATE/apk-files.txt"
            grep -Fx "lib/$abi/libbyedpi.so" "$LIMCORE_STATE/apk-files.txt" >/dev/null
            grep -Fx "lib/$abi/libhev-socks5-tunnel.so" "$LIMCORE_STATE/apk-files.txt" >/dev/null
            grep -Fx "lib/$abi/libgojni.so" "$LIMCORE_STATE/apk-files.txt" >/dev/null
        done
        export LIMCORE_KEYSTORE_PASSWORD="${LIMCORE_KEYSTORE_PASSWORD:-android}"
        CERT=$(mktemp)
        trap 'rm -f "$CERT"' EXIT
        keytool -exportcert -keystore "$LIMCORE_KEYSTORE" -alias "${LIMCORE_KEY_ALIAS:-androiddebugkey}" \
            -storepass:env LIMCORE_KEYSTORE_PASSWORD -file "$CERT" >/dev/null 2>&1
        EXPECTED=$(sha256sum "$CERT" | cut -d' ' -f1)
        apksigner verify --verbose --print-certs "$APK" > "$LIMCORE_STATE/apk-signature.txt"
        ACTUAL=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$LIMCORE_STATE/apk-signature.txt")
        [[ "$ACTUAL" == "$EXPECTED" ]] || { echo 'Signing certificate mismatch' >&2; exit 1; }
        GO_REPORT="${LIMCORE_ENV_ROOT:-$LIMCORE_STATE}/go-tests-task.jsonl"
        echo "Go test results: $GO_REPORT"
        (cd native/libcore && go run ./cmd/xray-patch)
        (cd native/libcore && go vet ./...)
        (cd native/libcore && go test -count=1 -json ./...) > "$GO_REPORT"
        sha256sum "$APK"
        ;;
    linux)
        . /etc/os-release
        [[ "$ID" == ubuntu && "$VERSION_ID" == 22.04 ]] || { echo 'Use the Ubuntu 22.04 build container; see docs/agent-builds.md.' >&2; exit 1; }
        (cd native/libcore && go run ./cmd/xray-patch && go vet ./cmd/limcore-core/ && go test ./cmd/limcore-core/)
        bash linux/build.sh Release --tests
        bash linux/package.sh
        bash linux/packages.sh
        command -v pnpm >/dev/null || { echo 'Node 22 + pnpm are needed for the Decky plugin.' >&2; exit 1; }
        bash decky/build.sh
        cp decky/out/LimCore-decky.zip linux/build/LimCore-decky.zip
        ;;
    openwrt)
        umask 077
        SIGNING_TMP=$(mktemp -d)
        trap 'rm -rf "$SIGNING_TMP"' EXIT
        export APK_SIGN_KEY="$SIGNING_TMP/LimCoreWRT"
        install -m600 signing/LimCoreWRT.key "$APK_SIGN_KEY"
        openssl pkey -in "$APK_SIGN_KEY" -pubout -outform DER -out "$SIGNING_TMP/actual.der" 2>/dev/null
        openssl pkey -pubin -in signing/LimCoreWRT.pub -outform DER -out "$SIGNING_TMP/expected.der" 2>/dev/null
        cmp "$SIGNING_TMP/expected.der" "$SIGNING_TMP/actual.der"
        openssl pkey -in "$APK_SIGN_KEY" -pubout -out openwrt/build/LimCoreWRT.pub 2>/dev/null
        (cd openwrt/build && fakeroot bash build-ipk.sh apk release && fakeroot bash build-ipk.sh ipk release && fakeroot bash build-ipk.sh ipk release legacy)
        ;;
    *) echo 'Usage: build-agent.sh android|linux|openwrt' >&2; exit 2 ;;
esac
