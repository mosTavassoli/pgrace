#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C PATH=/usr/bin:/bin
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
[[ $# == 1 ]] || { echo 'Use check, prepare, resume or offline.' >&2; exit 1; }
sha256sum --strict -c SHA256SUMS
case "$1" in
    check) exit 0 ;;
    prepare) mode=--prepare ;;
    resume) mode=--resume-sudo-check ;;
    offline) mode=--offline-nic-disconnected ;;
    *) echo 'Use check, prepare, resume or offline.' >&2; exit 1 ;;
esac
exec bash run.sh "$mode" "$(< fixture.sha256)"
