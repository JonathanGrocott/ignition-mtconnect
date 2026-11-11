#!/usr/bin/env bash

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

KEYSTORE="${MODULE_SIGNING_KEYSTORE:-$REPO_ROOT/certs/module-signing-keystore.jks}"
CERT_CHAIN="${MODULE_SIGNING_CHAIN:-$REPO_ROOT/certs/module-signing-chain.p7b}"
ALIAS="${MODULE_SIGNING_ALIAS:-ignition-mtconnect-self-signed}"
PASSWORD="${MODULE_SIGNING_PASSWORD:-ignition-mtconnect}"
MODULE_IN="${MODULE_IN:-$REPO_ROOT/mtconnect-build/build/mtconnect.unsigned.modl}"
MODULE_OUT="${MODULE_OUT:-$REPO_ROOT/mtconnect-build/build/mtconnect.modl}"

if [ ! -f "$MODULE_IN" ]; then
    echo "Missing unsigned module: $MODULE_IN" >&2
    exit 1
fi

if [ ! -s "$KEYSTORE" ] || [ ! -s "$CERT_CHAIN" ]; then
    if [ "${MODULE_SIGNING_REQUIRE_EXISTING:-0}" = "1" ] ||
        [ -n "${MODULE_SIGNING_KEYSTORE:-}" ] || [ -n "${MODULE_SIGNING_CHAIN:-}" ]; then
        echo "The configured module signing keystore and certificate chain are required." >&2
        exit 1
    fi
    "$REPO_ROOT/scripts/create-self-signed-module-cert.sh"
fi

SIGNER_JAR="$("$REPO_ROOT/scripts/download-module-signer.sh" | tail -n 1)"

echo "Signing $(basename "$MODULE_IN") -> $(basename "$MODULE_OUT")"
signing_dir="$(mktemp -d "$(dirname "$MODULE_OUT")/.module-signing.XXXXXX")"
signed_module="$signing_dir/module.modl"
trap 'rm -f "$signed_module"; rmdir "$signing_dir"' EXIT
java -jar "$SIGNER_JAR" \
    -keystore="$KEYSTORE" \
    -keystore-pwd="$PASSWORD" \
    -alias="$ALIAS" \
    -alias-pwd="$PASSWORD" \
    -chain="$CERT_CHAIN" \
    -module-in="$MODULE_IN" \
    -module-out="$signed_module"
mv "$signed_module" "$MODULE_OUT"
