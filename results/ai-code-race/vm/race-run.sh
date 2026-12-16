#!/usr/bin/env bash
# Phase 2 (OFFLINE): prove there is no network, then race the 10 samples in the frozen order.
set -uo pipefail
source ~/race-env.sh; cd ~/pgrace
R=~/pgrace/results/ai-code-race; mkdir -p $R
{
  echo "utc=$(date -u +%FT%TZ)"; echo "--- default route (must be empty):"; ip route | grep '^default' || echo "none"
  echo "--- outbound test (must fail):"; if curl -m 8 -sS -o /dev/null https://repo.maven.apache.org; then echo "ONLINE"; else echo "blocked"; fi
  echo "--- interfaces:"; ip -brief addr
  echo "--- env:"; uname -a; lsb_release -d; java -version 2>&1; mvn -v 2>&1 | head -1; docker version --format 'docker {{.Server.Version}}' 2>/dev/null || sg docker -c "docker version --format 'docker {{.Server.Version}}'"
} > $R/vm-isolation.log 2>&1
cat $R/vm-isolation.log
if grep -q "^ONLINE" $R/vm-isolation.log || ip route | grep -q '^default'; then echo "STOP: the VM is still online. Disconnect the network adapter first."; exit 1; fi
for s in claude-01 chatgpt-01 claude-02 chatgpt-02 claude-03 chatgpt-03 claude-04 chatgpt-04 claude-05 chatgpt-05; do
  echo "== $s"
  sg docker -c ". ~/race-env.sh && cd ~/pgrace && mvn -o -B -f case-studies/ai-code-race/pom.xml test -Dsample=samples/$s -DreviewedOffline=true" > /tmp/maven-$s.log 2>&1
  echo "   maven exit=$?"; mkdir -p $R/samples/$s; cp /tmp/maven-$s.log $R/samples/$s/maven.log
  grep -h "smoke\|Summary" $R/samples/$s/raw.log 2>/dev/null | sed 's/^/   /'
done
cd ~/pgrace; tar czf ~/race-results.tar.gz results; sha256sum ~/race-results.tar.gz
echo; echo "PHASE 2 DONE. Tell Claude 'races done' and send a photo/screenshot of the last lines."