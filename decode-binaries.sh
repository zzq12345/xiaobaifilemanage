#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
# Restore binary files stored as base64 text (for text-only push).
# Single:  path/to/file.png.b64        -> path/to/file.png
# Split:   path/to/file.jar.b64.part001 ... -> path/to/file.jar
find . -name '*.b64' -type f | sort | while IFS= read -r f; do
  base64 -d "$f" > "${f%.b64}"
  echo "decoded ${f%.b64}"
done
# split parts: group by prefix before .partNNN
find . -name '*.b64.part*' -type f | sed 's/\.part[0-9]*$//' | sort -u | while IFS= read -r prefix; do
  out="${prefix%.b64}"
  cat "$prefix".part* | base64 -d > "$out"
  echo "decoded $out (from parts)"
done
