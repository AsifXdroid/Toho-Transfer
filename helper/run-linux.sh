#!/bin/sh
# Test the helper on Linux (Asif's laptop) before the Windows install.
# Usage: ./run-linux.sh [root-folder]   (default: ~/PhoneTransfer)
set -eu
DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT="${1:-$HOME/PhoneTransfer}"
BIN="$DIR/dist/helper-linux-amd64"
[ -x "$BIN" ] || BIN="$DIR/dist/helper-linux"
if [ ! -x "$BIN" ]; then
  echo "Linux helper binary not found in $DIR/dist/" >&2
  exit 1
fi
mkdir -p "$ROOT"
echo "Transfer folder: $ROOT"
echo "Pairing code is printed below on first run (also: $ROOT/.phonetransfer/pairing-code.txt)"
echo "If ufw is enabled: sudo ufw allow 47821/tcp && sudo ufw allow 47822/udp"
echo "Stop with Ctrl-C."
exec "$BIN" -root "$ROOT"
