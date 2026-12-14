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
    bash "$(dirname "$0")/generate-key.sh" "$key"
fi
openssl pkcs12 -in "$key" -passin pass: -noout
base64 < "$key" | tr -d '\r\n' | gh secret set WATCHTOWER_ANDROID_SIGNING --repo "$repo"
echo "Keep a private encrypted backup of $key. It contains your signing key."
gh workflow run android.yml --ref master --repo "$repo"
