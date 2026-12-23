#!/usr/bin/env bash
# Asks PDOK for the BGT's roads (what build_surfaces.py reads), waits until they have made the file and downloads it.
#   fetch_bgt.sh out.zip ["POLYGON((x y, ...))" in RD metres; without it the whole country: over half an hour, 7 GB]
set -euo pipefail
api=https://api.pdok.nl/lv/bgt/download/v1_0
get=(curl -fsSL --retry 6 --retry-delay 20 --retry-all-errors --connect-timeout 30)
ask=$(jq -nc --arg where "${2:-}" '{featuretypes: ["wegdeel", "ondersteunendwegdeel"], format: "gmllight"} + if $where == "" then {} else {geofilter: $where} end')
id=$("${get[@]}" -H 'Content-Type: application/json' -d "$ask" "$api/full/custom" | jq -er .downloadRequestId)
for _ in $(seq 240); do
  file=$("${get[@]}" "$api/full/custom/$id/status" | jq -r '._links.download.href // empty')
  [ -n "$file" ] && break
  sleep 30
done
[ -n "$file" ] || { echo "PDOK hasn't made the file in two hours" >&2; exit 1; }
"${get[@]}" -o "$1" "$api/extract/${file##*/extract/}"
