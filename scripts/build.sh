#!/usr/bin/env bash
# Builds the API Client module. Signs with the Kyvis Labs key when available
# (SIGNING_DIR, defaulting to ~/data/kyvis); otherwise produces an unsigned .modl.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"

keys="${SIGNING_DIR:-$HOME/data/kyvis}"
signing=()
run=()
if [ -f "$keys/module-signing.pfx" ]; then
  signing=(
    "-Pignition.signing.keystoreFile=$keys/module-signing.pfx"
    "-Pignition.signing.certFile=$keys/module-signing.crt"
    "-Pignition.signing.certAlias=kyvis-module-signing"
  )
  # Pass passwords via environment rather than command-line args; bash is required
  # because dash (Ubuntu /bin/sh) strips dotted environment variable names.
  pw="$(tr -d '\n' < "$keys/module-signing.password")"
  run=(env
    "ORG_GRADLE_PROJECT_ignition.signing.keystorePassword=$pw"
    "ORG_GRADLE_PROJECT_ignition.signing.certPassword=$pw"
  )
fi

"${run[@]}" bash ./gradlew build --console=plain "${signing[@]}" "$@"
