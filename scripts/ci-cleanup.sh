#!/usr/bin/env bash
# Safe, idempotent cleanup of GitHub Actions storage for THIS repository.
#
# Touches only: Actions artifacts, completed workflow runs, Actions caches.
# Never touches: source, branches, tags, Releases, secrets, keystore, other repos.
#
# Env: GH_TOKEN (the workflow's GITHUB_TOKEN, needs actions: write), GITHUB_REPOSITORY,
#      DRY_RUN=true|false, optional GITHUB_RUN_ID, GITHUB_STEP_SUMMARY.
set -euo pipefail

REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}"
DRY_RUN="${DRY_RUN:-false}"
CUR_RUN="${GITHUB_RUN_ID:-0}"

FAILED_RUN_DAYS="${FAILED_RUN_DAYS:-2}"   # failed/cancelled runs older than this are deleted
OK_RUN_DAYS="${OK_RUN_DAYS:-7}"           # successful push/PR runs older than this ...
KEEP_OK_RUNS="${KEEP_OK_RUNS:-10}"        # ... beyond the newest N are deleted
KEEP_SCHEDULE_RUNS="${KEEP_SCHEDULE_RUNS:-2}"
CACHE_DAYS="${CACHE_DAYS:-3}"             # caches not accessed for this long are deleted

del() { # del <api-path> ; returns 0 on success or already-gone
  if [ "$DRY_RUN" = "true" ]; then return 0; fi
  gh api -X DELETE "$1" >/dev/null 2>&1 || { echo "  (skip: could not delete $1)"; return 1; }
}

fmt_mb() { awk -v b="$1" 'BEGIN{printf "%.1f MB", b/1048576}'; }

ART_N=0; ART_B=0; RUN_N=0; CACHE_N=0; CACHE_B=0; CACHE_SKIPPED=""
REPORT=""
log() { echo "$*"; REPORT+="$*"$'\n'; }

[ "$DRY_RUN" = "true" ] && log "**DRY RUN - nothing is deleted.**" && log ""

# ---------------------------------------------------------------- 1. artifacts
# Keep only the newest non-expired artifact per name; delete older duplicates.
log "### Artifacts"
ARTS=$(gh api --paginate "repos/$REPO/actions/artifacts?per_page=100" \
        --jq '.artifacts[] | select(.expired|not) | {id,name,size:.size_in_bytes,created_at}' | jq -s '.')
ART_BEFORE=$(jq 'map(.size)|add // 0' <<<"$ARTS")
while IFS=$'\t' read -r id name size; do
  [ -n "${id:-}" ] || continue
  if del "repos/$REPO/actions/artifacts/$id"; then
    ART_N=$((ART_N+1)); ART_B=$((ART_B+size)); echo "  artifact $id ($name, $(fmt_mb "$size"))"
  fi
done < <(jq -r 'group_by(.name)[] | sort_by(.created_at) | reverse | .[1:][] | [.id,.name,.size] | @tsv' <<<"$ARTS")
log "- active artifacts before: $(jq 'length' <<<"$ARTS") ($(fmt_mb "$ART_BEFORE"))"
log "- removed older duplicates: $ART_N ($(fmt_mb "$ART_B"))"
log ""

# ------------------------------------------------------------- 2. workflow runs
# Only COMPLETED runs. Never the current run, never release.yml runs, never successful
# workflow_dispatch runs (those can be "publish" runs that produced an official release).
log "### Workflow runs"
RUNS=$(gh api --paginate "repos/$REPO/actions/runs?status=completed&per_page=100" \
        --jq '.workflow_runs[] | {id,conclusion,event,created_at,path}' | jq -s '.')
RUN_IDS=$(jq -r --argjson cur "$CUR_RUN" --argjson fd "$FAILED_RUN_DAYS" --argjson od "$OK_RUN_DAYS" \
  --argjson keep "$KEEP_OK_RUNS" --argjson keeps "$KEEP_SCHEDULE_RUNS" '
  def age: (now - (.created_at | fromdateiso8601)) / 86400;
  def newest_first: sort_by(.created_at) | reverse;
  [ .[] | select(.id != $cur) | select((.path // "") | test("release\\.yml") | not) ] as $r
  | ( $r | map(select((.conclusion // "") as $c | (["failure","cancelled","timed_out","startup_failure"] | index($c)) != null and age > $fd)) ) as $bad
  | ( $r | map(select(.conclusion == "success" and (.event == "push" or .event == "pull_request"))) | newest_first | .[$keep:] | map(select(age > $od)) ) as $oldok
  | ( $r | map(select(.conclusion == "success" and .event == "schedule")) | newest_first | .[$keeps:] | map(select(age > 1)) ) as $sched
  | ($bad + $oldok + $sched) | map(.id) | unique | .[]' <<<"$RUNS")
for id in $RUN_IDS; do
  if del "repos/$REPO/actions/runs/$id"; then RUN_N=$((RUN_N+1)); echo "  run $id"; fi
done
log "- completed runs found: $(jq 'length' <<<"$RUNS")"
log "- removed (old failed/cancelled, old successful, old cleanup runs): $RUN_N"
log "- run logs are not itemised by the API, so no size is reported for runs"
log ""

# ------------------------------------------------------------------- 3. caches
log "### Actions cache"
CACHES=$(gh api --paginate "repos/$REPO/actions/caches?per_page=100" \
          --jq '.actions_caches[] | {id,key,ref,size:.size_in_bytes,last_accessed_at}' | jq -s '.')
CACHE_BEFORE=$(jq 'map(.size)|add // 0' <<<"$CACHES")
ACTIVE=0
for s in in_progress queued waiting; do
  n=$(gh api "repos/$REPO/actions/runs?status=$s&per_page=100" \
        --jq "[.workflow_runs[] | select(.id != $CUR_RUN)] | length")
  ACTIVE=$((ACTIVE+n))
done
if [ "$ACTIVE" -gt 0 ]; then
  CACHE_SKIPPED="$ACTIVE run(s) active/queued - cache cleanup skipped to avoid hurting a running build"
  log "- $CACHE_SKIPPED"
else
  while IFS=$'\t' read -r id key size; do
    [ -n "${id:-}" ] || continue
    if del "repos/$REPO/actions/caches/$id"; then
      CACHE_N=$((CACHE_N+1)); CACHE_B=$((CACHE_B+size)); echo "  cache $id ($key, $(fmt_mb "$size"))"
    fi
  done < <(jq -r --argjson d "$CACHE_DAYS" '.[] | select((now - (.last_accessed_at | fromdateiso8601)) / 86400 > $d) | [.id,.key,.size] | @tsv' <<<"$CACHES")
fi
log "- caches before: $(jq 'length' <<<"$CACHES") ($(fmt_mb "$CACHE_BEFORE"), repo limit is 10 GB)"
log "- removed (not accessed for $CACHE_DAYS+ days): $CACHE_N ($(fmt_mb "$CACHE_B"))"
log ""

TOTAL=$((ART_B+CACHE_B))
log "### Summary"
log "- storage freed (artifacts + caches): $(fmt_mb "$TOTAL")"
log "- untouched by design: Releases, tags, branches, source, secrets, keystore, updates repo"

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  { echo "## Actions cleanup report"; echo; printf '%s' "$REPORT"; } >> "$GITHUB_STEP_SUMMARY"
fi
