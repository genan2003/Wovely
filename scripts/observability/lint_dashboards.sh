#!/usr/bin/env bash
# Lints the provisioned Grafana dashboards (PLAN.md 10.1): each file is JSON with a uid and a title, and every panel
# (and target) names one of the provisioned datasource uids, so no panel opens with "datasource not found".
# Usage: scripts/observability/lint_dashboards.sh [dashboard-dir]
set -euo pipefail
dir="${1:-infra/observability/grafana/dashboards}"
allowed='["prometheus","tempo","loki"]'
status=0
shopt -s nullglob
files=("$dir"/*.json)
if [ ${#files[@]} -eq 0 ]; then
  echo "no dashboards in $dir" >&2
  exit 1
fi
for f in "${files[@]}"; do
  if ! jq empty "$f" 2>/dev/null; then
    echo "$f: not valid JSON" >&2; status=1; continue
  fi
  if ! jq -e '(.uid | type == "string" and length > 0) and (.title | type == "string" and length > 0)' "$f" >/dev/null; then
    echo "$f: missing uid or title" >&2; status=1
  fi
  bad=$(jq -r --argjson ok "$allowed" '
    [.panels[]? | (., .panels[]?)] | .[]
    | . as $p
    | ([$p.datasource?] + [$p.targets[]?.datasource?]) | map(select(. != null))
    | map(select((.uid // "") as $u | ($ok | index($u)) == null))
    | select(length > 0)
    | "\($p.title // "(untitled)"): datasource uid \(map(.uid // "none") | join(","))"' "$f")
  if [ -n "$bad" ]; then
    while IFS= read -r line; do echo "$f: $line" >&2; done <<< "$bad"; status=1
  fi
  if jq -e '[.panels[]? | (., .panels[]?) | select(.type != "row" and .datasource == null)] | length > 0' "$f" >/dev/null; then
    echo "$f: a panel has no datasource" >&2; status=1
  fi
done
[ $status -eq 0 ] && echo "dashboards ok: ${#files[@]}"
exit $status
