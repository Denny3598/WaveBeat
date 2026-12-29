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
#
# Integrity (J8/G57): target hanya di bawah app/src/main/,
# tanpa "..", hasil decode wajib magic PNG/JPEG yang cocok
# ekstensinya, dan .tmp selalu dibersihkan saat gagal.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d assets-src ] || exit 0
find assets-src -name '*.b64' -type f | sort | while IFS= read -r b64; do
  target="${b64#assets-src/}"
  target="${target%.b64}"
  case "$target" in
    app/src/main/*) ;;
    *) echo "SKIP di luar allowlist: $target" >&2; exit 1 ;;
  esac
  case "$target" in
    *".."*|/*) echo "SKIP target tidak aman: $target" >&2; exit 1 ;;
  esac
  mkdir -p "$(dirname "$target")"
  tmp="$target.tmp.$$"
  trap 'rm -f "$tmp"' EXIT
  base64 -d "$b64" > "$tmp"
  magic="$(head -c 4 "$tmp" | od -An -tx1 | tr -d ' \n')"
  case "$target" in
    *.png)
      [ "$magic" = "89504e47" ] || {
        echo "BUKAN PNG: $target ($magic)" >&2; exit 1; } ;;
    *.jpg|*.jpeg)
      case "$magic" in
        ffd8*) ;;
        *) echo "BUKAN JPEG: $target ($magic)" >&2; exit 1 ;;
      esac ;;
    *.mp4)
      magic2="$(dd if="$tmp" bs=1 skip=4 count=4 2>/dev/null)"
      [ "$magic2" = "ftyp" ] || { echo "BUKAN MP4: $target" >&2; exit 1; } ;;
    *.ttf|*.otf)
      case "$magic" in
        00010000|4f54544f|74727565|74746366) ;;
        *) echo "BUKAN FONT: $target ($magic)" >&2; exit 1 ;;
      esac ;;
    *)
      echo "SKIP ekstensi tak dikenal: $target" >&2; exit 1 ;;
  esac
  if [ -f "$target" ] && cmp -s "$tmp" "$target"; then
    rm -f "$tmp"
  else
    mv "$tmp" "$target"
    echo "materialized: $target"
  fi
  trap - EXIT
done
