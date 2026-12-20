#!/usr/bin/env bash
set -euo pipefail
. "$(dirname -- "${BASH_SOURCE[0]}")/sudo-check.sh"

denial='User runner is not allowed to run sudo on armc-guest.'
runner_sudo_denied 0 "$denial" 1
runner_sudo_denied 1 "$denial" 1

reject() {
  if runner_sudo_denied "$@"; then
    echo 'Unexpectedly accepted a non-denial or inconclusive result.' >&2
    exit 1
  fi
}

reject 0 "$denial" 0
reject 2 "$denial" 1
reject 1 'sudo: permission denied' 1
reject 0 'User some-other-user is not allowed to run sudo on armc-guest.' 1
reject 0 'User runner may run the following commands on armc-guest:' 1
reject 0 "$denial"$'\n    (ALL) ALL' 1
echo 'Sudo listing regression checks passed.'
