#!/usr/bin/env bash
# Interpret sudo's read-only policy listings. Never execute the inspected command.
runner_sudo_denied() {
  local listing_status=$1 listing=$2 command_status=$3
  local denial='^User runner is not allowed to run sudo on [[:alnum:]_.-]+[.]?$'
  # With no command, `sudo -l` may succeed at displaying a denial. Require
  # that explicit denial as the entire listing, and a denied specific check.
  [[ $listing_status == 0 || $listing_status == 1 ]] &&
    [[ $listing != *$'\n'* && $listing =~ $denial && $command_status == 1 ]]
}
