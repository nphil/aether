#!/usr/bin/env bash
# Generates a permanent Android release signing keystore outside the git workspace.
set -euo pipefail

export PATH="${JAVA_HOME:-/data/home/toolchains/jdk21}/bin:/data/home/toolchains/jdk21/bin:$PATH"

OUT_PATH="${1:-/data/home/.secrets/aether-release.jks}"
ALIAS="${AETHER_KEY_ALIAS:-release}"

if [ -f "$OUT_PATH" ]; then
    echo "Keystore already exists at $OUT_PATH (refusing to overwrite)" >&2
    exit 0
fi

mkdir -p "$(dirname "$OUT_PATH")"
PASS="${AETHER_KEYSTORE_PASSWORD:-$(openssl rand -hex 24)}"

keytool -genkeypair -v \
    -keystore "$OUT_PATH" \
    -alias "$ALIAS" \
    -keyalg RSA \
    -keysize 4096 \
    -validity 10950 \
    -storepass "$PASS" \
    -keypass "$PASS" \
    -dname "CN=nphil, OU=Thermal, O=nateshome.net, L=Home, ST=Lab, C=US"

chmod 600 "$OUT_PATH"
echo "Generated permanent keystore: $OUT_PATH (alias=$ALIAS)"
echo "Store password securely (printed to stdout once): $PASS"
