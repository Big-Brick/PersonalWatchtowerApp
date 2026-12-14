#!/usr/bin/env bash
# Run once as the repository owner on a trusted machine.
set -euo pipefail
umask 077
repo=Big-Brick/PersonalWatchtowerApp
dir="${XDG_CONFIG_HOME:-$HOME/.config}/personal-watchtower"
key="$dir/android-release.p12"
for tool in openssl gh base64; do
    command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 1; }
done
gh auth status --hostname github.com
existing=$(gh secret list --repo "$repo" --json name --jq '.[].name')
if grep -qx WATCHTOWER_ANDROID_SIGNING <<< "$existing"; then
    echo "Signing is already configured. Keeping the existing secret."
    gh workflow run android.yml --ref master --repo "$repo"
    exit 0
fi
mkdir -p "$dir"
if [[ ! -e "$key" ]]; then
    releases=$(gh release list --repo "$repo" --json tagName --jq '.[].tagName')
    if grep -q '^android-' <<< "$releases"; then
        echo "Restore the original $key from backup before continuing." >&2
        exit 1
    fi
    temp=$(mktemp -d "$dir/setup.XXXXXXXX")
    trap 'rm -f "$temp/key.pem" "$temp/cert.pem" "$temp/new.p12"; rmdir "$temp"' EXIT
    openssl req -newkey rsa:3072 -x509 -sha256 -days 12000 -nodes \
        -subj '/CN=Personal Watchtower Android/' \
        -keyout "$temp/key.pem" -out "$temp/cert.pem"
    openssl pkcs12 -export -name watchtower -in "$temp/cert.pem" \
        -inkey "$temp/key.pem" -out "$temp/new.p12" -passout pass:
    ln "$temp/new.p12" "$key"
fi
openssl pkcs12 -in "$key" -passin pass: -noout
base64 < "$key" | tr -d '\r\n' | gh secret set WATCHTOWER_ANDROID_SIGNING --repo "$repo"
echo "Keep a private encrypted backup of $key. It contains your signing key."
gh workflow run android.yml --ref master --repo "$repo"
