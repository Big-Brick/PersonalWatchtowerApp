#!/usr/bin/env bash
set -euo pipefail
tools="$ANDROID_HOME/build-tools/35.0.0"
fingerprint() {
    "$tools/apksigner" verify --print-certs "$1" | grep 'certificate SHA-256 digest:'
}
version_code() {
    "$tools/aapt" dump badging "$1" |
        sed -n "s/^package: name='ua\.bigbrick\.watchtower\.stable' versionCode='\([0-9]*\)'.*/\1/p"
}
old_cert=$(fingerprint "$1")
new_cert=$(fingerprint "$2")
if [[ "$old_cert" != "$new_cert" ]]; then
    echo "::error::Unexpected signing certificate"
    exit 1
fi
old_code=$(version_code "$1")
new_code=$(version_code "$2")
if [[ ! "$old_code" =~ ^[0-9]+$ || ! "$new_code" =~ ^[0-9]+$ || "$new_code" -le "$old_code" ]]; then
    echo "::error::Wrong package name or non-increasing version code"
    exit 1
fi
echo "Same signing certificate and stable application ID, version $old_code -> $new_code."
