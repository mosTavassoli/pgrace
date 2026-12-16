#!/usr/bin/env bash
# Phase 2 (OFFLINE): verify isolation, then process the frozen Arm B slot order.
set -uo pipefail
. ~/race-b-env.sh; cd ~/pgrace-b || exit 1
R="$HOME/pgrace-b/results/ai-code-race-b"; mkdir -p "$R"
{
  echo "utc=$(date -u +%FT%TZ)"; echo "--- default route (must be empty):"; ip route | grep '^default' || echo "none"
  echo "--- outbound test (must fail):"; if curl -m 8 -sS -o /dev/null https://repo.maven.apache.org; then echo "ONLINE"; else echo "blocked"; fi
  echo "--- interfaces:"; ip -brief addr
  echo "--- env:"; uname -a; lsb_release -d; java -version 2>&1; mvn -v 2>&1 | head -1; docker version --format 'docker {{.Server.Version}}' 2>/dev/null || sg docker -c "docker version --format 'docker {{.Server.Version}}'"
} > "$R/vm-isolation.log" 2>&1
cat "$R/vm-isolation.log"
if grep -q '^ONLINE' "$R/vm-isolation.log" || ip route | grep -q '^default'; then echo "STOP: the VM is still online. Disconnect the network adapter first."; exit 1; fi
slots=(claude-01 chatgpt-01 claude-02 chatgpt-02 claude-03 chatgpt-03 claude-04 chatgpt-04 claude-05 chatgpt-05)
for s in "${slots[@]}"; do
  metadata="case-studies/ai-code-race/samples-b/$s/metadata.md"
  if ! grep -Eq '^- Model shown .+: .+' "$metadata" || ! grep -Eq '^- UTC time: .+' "$metadata" || grep -Eq '^- (Model shown|UTC time).*FILL IN' "$metadata"; then
    echo "STOP: model label or UTC time pending for $s. Verify metadata and refresh stage 2 before running."; exit 1
  fi
done
for s in "${slots[@]}"; do
  extraction=primary
  extraction_flag=
  case "$s" in
    chatgpt-02|chatgpt-03) extraction=secondary; extraction_flag='-Dextraction=secondary' ;;
  esac
  echo "== $s ($extraction extraction)"
  mkdir -p "$R/$s"
  if [ -e "$R/$s/raw.log" ]; then echo "STOP: $s already started; do not rerun it."; exit 1; fi
  echo "$extraction" > "$R/$s/extraction-mode.txt"
  sg docker -c ". ~/race-b-env.sh && cd ~/pgrace-b && mvn -o -B -f case-studies/ai-code-race/pom.xml test -Dsample=samples-b/$s -DreviewedOffline=true $extraction_flag" > "/tmp/b-maven-$s.log" 2>&1
  echo "   maven exit=$?"; mkdir -p "$R/$s"; cp "/tmp/b-maven-$s.log" "$R/$s/maven.log"
  grep -h "smoke\|Summary" "$R/$s/raw.log" 2>/dev/null | sed 's/^/   /'
done
tar czf ~/race-results-b.tar.gz results/ai-code-race-b
sha256sum ~/race-results-b.tar.gz
echo "PHASE 2 DONE. Record the VM hash before reconnecting to retrieve the archive."
