#!/usr/bin/env bash
set -euo pipefail
umask 077
tools="$ANDROID_HOME/build-tools/35.0.0"
temp=$(mktemp -d)
trap 'rm -f "$temp/key.p12"; rmdir "$temp"' EXIT
printf '%s' "${WATCHTOWER_ANDROID_SIGNING:?Missing release key}" | base64 --decode > "$temp/key.p12"
unset WATCHTOWER_ANDROID_SIGNING
"$tools/apksigner" sign --ks "$temp/key.p12" --ks-type PKCS12 --ks-key-alias watchtower \
    --ks-pass pass: --key-pass pass: --out PersonalWatchtower.apk "$1"
"$tools/apksigner" verify --verbose --print-certs PersonalWatchtower.apk
