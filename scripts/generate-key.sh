#!/usr/bin/env bash
set -euo pipefail
umask 077
key=$1
dir=$(dirname "$key")
temp=$(mktemp -d "$dir/setup.XXXXXXXX")
trap 'rm -f "$temp/key.pem" "$temp/cert.pem" "$temp/new.p12"; rmdir "$temp"' EXIT
openssl req -newkey rsa:3072 -x509 -sha256 -days 12000 -nodes \
    -subj '/CN=Personal Watchtower Android/' \
    -keyout "$temp/key.pem" -out "$temp/cert.pem"
openssl pkcs12 -export -name watchtower -in "$temp/cert.pem" \
    -inkey "$temp/key.pem" -out "$temp/new.p12" -passout pass:
ln "$temp/new.p12" "$key"
