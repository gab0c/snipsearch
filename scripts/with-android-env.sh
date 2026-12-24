#!/usr/bin/env bash
set -euo pipefail

# Agent commands often run in fresh, non-interactive shells.
profile="${XDG_CONFIG_HOME:-$HOME/.config}/snipsearch/android-env"
if [[ -r "$profile" ]]; then
    # shellcheck source=/dev/null
    source "$profile"
fi
if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
    exec "$@"
fi
