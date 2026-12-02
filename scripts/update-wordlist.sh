#!/usr/bin/env bash
# Regenerates src/main/resources/xwordlist.dict from the Crossword Nexus Collaborative Word List
# (MIT licensed, https://github.com/Crossword-Nexus/collaborative-word-list).
#
# Keeps letters-only entries of 2-8 letters scoring at least 40. Dictionary filters further at load time
# (by default to a score of 50 or more, plus anything in allowlist.txt, minus anything in blocklist.txt).
set -euo pipefail
cd "$(dirname "$0")/.."
url=https://raw.githubusercontent.com/Crossword-Nexus/collaborative-word-list/main/xwordlist.dict
curl -fsSL "$url" \
  | tr -d '\r' \
  | awk -F';' '$1 ~ /^[A-Za-z]+$/ && length($1) >= 2 && length($1) <= 8 && $2 + 0 >= 40 { print toupper($1) ";" $2 }' \
  | sort -u > src/main/resources/xwordlist.dict
wc -l src/main/resources/xwordlist.dict
