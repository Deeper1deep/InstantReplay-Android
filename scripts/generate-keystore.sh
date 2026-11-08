#!/usr/bin/env bash
# One-time helper. Creates the release keystore OUTSIDE the repo and prints how to store it as secrets.
# Never run this again once a keystore exists - a new key breaks in-place updates.
set -euo pipefail
OUT="${1:-$HOME/instantreplay-signing}"
mkdir -p "$OUT"; cd "$OUT"
[ -f instantreplay-release.jks ] && { echo "Keystore already exists - aborting."; exit 1; }
PW=$(openssl rand -base64 36 | tr -dc 'A-Za-z0-9' | head -c 32)
keytool -genkeypair -keystore instantreplay-release.jks -alias instantreplay -keyalg RSA -keysize 4096 \
  -validity 10000 -storepass "$PW" -keypass "$PW" -dname "CN=Instant Replay, O=Deeper1deep"
base64 -w0 instantreplay-release.jks > keystore.b64
echo "KEYSTORE_PASSWORD=KEY_PASSWORD=$PW" > secrets.txt
echo "Saved to $OUT. Back it up securely and add the GitHub secrets."
