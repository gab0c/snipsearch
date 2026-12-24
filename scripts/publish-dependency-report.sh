#!/usr/bin/env bash
# Keeps one GitHub issue in step with the report from report-outdated-dependencies.py.
# An empty report closes the issue. Closing the issue by hand dismisses that exact report:
# a new issue is opened only once the list changes.
set -euo pipefail

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <report.md>" >&2
    exit 2
fi
report=$1
export TITLE="Gradle dependencies have newer versions"

# Anyone can open an issue with this title, so only the workflow's own count.
found=$(gh api --method GET "repos/$GH_REPO/issues" \
    -f creator='github-actions[bot]' -f state=all -F per_page=100 \
    --jq '[.[] | select(.title == env.TITLE and .pull_request == null)][0] // empty | "\(.number) \(.state)"')
read -r number state <<< "$found" || true

if [ ! -s "$report" ]; then
    if [ "$state" = open ]; then
        gh issue close "$number" --comment "Every pinned version is current."
    fi
    echo "Every pinned version is current."
    exit 0
fi

if [ -n "$number" ] && [ "$(gh issue view "$number" --json body --jq .body | tr -d '\r')" = "$(cat "$report")" ]; then
    echo "Issue #$number ($state) already has this report."
elif [ "$state" = open ]; then
    gh issue edit "$number" --body-file "$report"
else
    gh issue create --title "$TITLE" --label dependencies --body-file "$report"
fi
