#!/usr/bin/env bash
set -euo pipefail

SERVER_ROOT="${1:-}"
BACKUP_DIR="${2:-./backups}"
if [[ -z "$SERVER_ROOT" || ! -d "$SERVER_ROOT" ]]; then
  echo "Usage: $0 /path/to/server [/path/to/backups]" >&2
  exit 2
fi
SERVER_ROOT="$(cd "$SERVER_ROOT" && pwd)"
if pgrep -af '[j]ava.*paper.*\.jar|[j]ava.*server\.jar' >/dev/null; then
  echo "A Java Minecraft server may be running. Stop it cleanly before backing up worlds and SQLite." >&2
  exit 1
fi
mkdir -p "$BACKUP_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$BACKUP_DIR/SoulHunter-server-$STAMP.tar.gz"
paths=()
while IFS= read -r -d '' level_file; do
  rel="${level_file#"$SERVER_ROOT/"}"
  paths+=("${rel%/level.dat}")
done < <(find "$SERVER_ROOT" -mindepth 2 -maxdepth 2 -type f -name level.dat -print0)
[[ -d "$SERVER_ROOT/plugins/SoulHunter" ]] && paths+=("plugins/SoulHunter")
if [[ ${#paths[@]} -eq 0 ]]; then
  echo "No world folders or plugins/SoulHunter data folder found." >&2
  exit 1
fi
tar -czf "$OUT" -C "$SERVER_ROOT" "${paths[@]}"
echo "Backup created: $OUT"
