#!/usr/bin/env bash
# Materialize binary assets (launcher icons, notification icon,
# avatar) from base64 text sources in assets-src/.
#
# Why: binary files cannot be pushed through Muse's GitHub
# connector, so the repo stores them as .b64 text and build.sh
# decodes them here before aapt2 runs. Idempotent: a file is
# only rewritten when missing or different.
#
# Layout: assets-src/<repo-relative target path>.b64
#   e.g. assets-src/app/src/main/res/mipmap-mdpi/ic_launcher.png.b64
#     -> app/src/main/res/mipmap-mdpi/ic_launcher.png
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d assets-src ] || exit 0
find assets-src -name '*.b64' -type f | sort | while IFS= read -r b64; do
  target="${b64#assets-src/}"
  target="${target%.b64}"
  mkdir -p "$(dirname "$target")"
  tmp="$target.tmp.$$"
  base64 -d "$b64" > "$tmp"
  if [ -f "$target" ] && cmp -s "$tmp" "$target"; then
    rm -f "$tmp"
  else
    mv "$tmp" "$target"
    echo "materialized: $target"
  fi
done
