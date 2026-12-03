#!/usr/bin/env bash
# Flyway migration version guard.
#
# Parallel branches may each reserve new versions. A merge that brings two files
# with the same numeric version (for example V30__a.sql and V30__b.sql) fails only
# when the application starts and Flyway validates the merged directory. This
# check catches that collision at merge/CI time with a readable message.
#
# Gaps are allowed: a parallel branch may reserve V30 while this branch uses
# V31-V37, so only duplicates and malformed names fail.
#
# H2 2.3 also rejects partial indexes (`CREATE ... INDEX ... WHERE`), and that
# failure only appears when the application starts. Reject those statements here.
#
# Usage: scripts/check-migrations.sh [migration-dir]
# Exit:  0 = every migration has a unique version, a valid name, and no partial index
#        1 = duplicate version, malformed filename, or a partial index H2 cannot run
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MIGRATION_DIR="${1:-$ROOT_DIR/backend/src/main/resources/db/migration}"

if [[ ! -d "$MIGRATION_DIR" ]]; then
  echo "migration dir not found: $MIGRATION_DIR" >&2
  exit 1
fi

declare -A seen=()
failures=0
scanned=0
shopt -s nullglob

for file in "$MIGRATION_DIR"/V*.sql; do
  scanned=$((scanned + 1))
  name="$(basename "$file")"
  if [[ ! "$name" =~ ^V([0-9]+)__[A-Za-z0-9_]+\.sql$ ]]; then
    echo "invalid migration filename: $name (expected V<number>__<snake_case>.sql)" >&2
    failures=$((failures + 1))
    continue
  fi

  # Normalise leading zeros so V030 and V30 collide like Flyway would.
  version=$((10#${BASH_REMATCH[1]}))
  if [[ -n "${seen[$version]:-}" ]]; then
    echo "duplicate migration version V$version: ${seen[$version]} and $name" >&2
    failures=$((failures + 1))
  else
    seen[$version]="$name"
  fi

  # H2 2.3 has no partial indexes. A statement such as
  #   CREATE UNIQUE INDEX uk_x ON t (a) WHERE a IS NOT NULL;
  # passes the filename/version checks but fails when the app starts.
  # Split the file on semicolons and inspect each statement, ignoring -- comments.
  partial_index="$(
    awk '
      BEGIN { RS = ";" }
      {
        stmt = $0
        gsub(/--[^\n]*/, "", stmt)
        low = tolower(stmt)
        if (low ~ /create[[:space:]]+(unique[[:space:]]+)?index/ \
            && low ~ /(^|[^[:alnum:]_])where([^[:alnum:]_]|$)/) {
          print $0
        }
      }
    ' "$file"
  )"
  if [[ -n "$partial_index" ]]; then
    echo "$name: partial index is not supported by H2 2.3; use a plain unique index" >&2
    failures=$((failures + 1))
  fi
done

if [[ $failures -gt 0 ]]; then
  echo "migration check failed: $failures problem(s)" >&2
  exit 1
fi

# 扫到 0 个迁移文件时不能报 ok：目录写错、挂载丢失或 grep 路径漂移都会让这个
# 守卫静默失效（打印 0 unique versions 却 exit 0，等于没检查）。
if [[ $scanned -eq 0 ]]; then
  echo "migrations fail: no V*.sql found in $MIGRATION_DIR" >&2
  exit 1
fi

echo "migrations ok: ${#seen[@]} unique versions"
