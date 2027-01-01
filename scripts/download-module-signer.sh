#!/usr/bin/env bash

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

VERSION="${MODULE_SIGNER_VERSION:-0.0.1.ia}"
SIGNER_DIR="${MODULE_SIGNER_DIR:-$REPO_ROOT/tools/module-signer}"
SIGNER_JAR="${MODULE_SIGNER_JAR:-$SIGNER_DIR/module-signer-$VERSION-jar-with-dependencies.jar}"
SIGNER_URL="${MODULE_SIGNER_URL:-https://nexus.inductiveautomation.com/repository/inductiveautomation-releases/com/inductiveautomation/ignitionsdk/module-signer/$VERSION/module-signer-$VERSION-jar-with-dependencies.jar}"

# Verify cached files too. A different signer must have its own pinned digest.
EXPECTED_SHA256="${MODULE_SIGNER_SHA256:-}"
if [[ -z "$EXPECTED_SHA256" && "$VERSION" == "0.0.1.ia" ]]; then
    EXPECTED_SHA256="c791fbda9cef39568231ae01b7a01e732858f5aaaf752eb1567fe0ebe5630836"
fi
if [[ ! "$EXPECTED_SHA256" =~ ^[[:xdigit:]]{64}$ ]]; then
    echo "Set MODULE_SIGNER_SHA256 for signer $VERSION" >&2
    exit 1
fi

verify_signer() {
    local digest
    if command -v sha256sum >/dev/null; then
        digest="$(sha256sum < "$1")"
    else
        digest="$(shasum -a 256 < "$1")"
    fi
    if [[ "${digest%% *}" != "$EXPECTED_SHA256" ]]; then
        echo "Unexpected SHA-256 for module-signer $VERSION" >&2
        exit 1
    fi
}

if [[ -f "$SIGNER_JAR" ]]; then
    verify_signer "$SIGNER_JAR"
else
    mkdir -p "$(dirname "$SIGNER_JAR")"
    tmp="$(mktemp "$SIGNER_JAR.XXXXXX")"
    trap 'rm -f "$tmp"' EXIT
    curl -fsSL "$SIGNER_URL" -o "$tmp"
    verify_signer "$tmp"
    mv "$tmp" "$SIGNER_JAR"
fi

echo "$SIGNER_JAR"
