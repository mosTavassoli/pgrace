#!/usr/bin/env bash
# Phase 1 (ONLINE): tools and fixture, trusted controls, then Arm B samples as text.
set -euo pipefail
H=http://172.21.0.1:8000
echo "== 1/6 packages"; sudo apt-get update -qq; sudo apt-get install -y -qq curl ca-certificates tar >/dev/null
echo "== 2/6 docker"; command -v docker >/dev/null || curl -fsSL https://get.docker.com | sudo sh >/dev/null
sudo usermod -aG docker "$USER"
echo "== 3/6 Temurin 21.0.13+9 + Maven 3.9.11"; mkdir -p ~/tools; cd ~/tools
[ -d jdk-21.0.13+9 ] || curl -fsSL https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz | tar xz
[ -d apache-maven-3.9.11 ] || curl -fsSL https://archive.apache.org/dist/maven/maven-3/3.9.11/binaries/apache-maven-3.9.11-bin.tar.gz | tar xz
cat > ~/race-b-env.sh <<'EOF'
export JAVA_HOME=$HOME/tools/jdk-21.0.13+9
export PATH=$JAVA_HOME/bin:$HOME/tools/apache-maven-3.9.11/bin:$PATH
export TESTCONTAINERS_RYUK_DISABLED=true
EOF
echo "== 4/6 fixture (no samples)"; mkdir -p ~/pgrace-b; cd ~/pgrace-b
curl -fsSL "$H/stage1-fixture.tar.gz" -o /tmp/b-s1.tgz; echo "30979d3e25f25634f0dc1b001754dcd7a6f2b199eec1a21fad8ecc5ab347f244  /tmp/b-s1.tgz" | sha256sum -c -; tar xzf /tmp/b-s1.tgz
curl -fsSL "$H/race-run.sh" -o ~/race-run-b.sh; chmod +x ~/race-run-b.sh
echo "== 5/6 controls (preloads Maven deps and the PostgreSQL image)"
for c in unsafe atomic; do
  sg docker -c ". ~/race-b-env.sh && cd ~/pgrace-b && mvn -B -f case-studies/ai-code-race/pom.xml test -Dsample=controls/$c" > "/tmp/b-control-$c.log" 2>&1 || { echo "CONTROL $c FAILED"; tail -30 "/tmp/b-control-$c.log"; exit 1; }
  dest="results/ai-code-race-b/controls-vm/$c"
  mkdir -p "$dest"
  cp -R "results/ai-code-race/controls/$c/." "$dest/"
  cp "/tmp/b-control-$c.log" "$dest/maven.log"
  grep -h "Summary" "$dest/raw.log"
done
echo "== 6/6 samples (text only, not run)"; curl -fsSL "$H/stage2-samples-b.tar.gz" -o /tmp/b-s2.tgz; echo "4c74f9d15fcf9e388e15712e5832b8d00b16cb7163b8cc35d67564e9d9f72b07  /tmp/b-s2.tgz" | sha256sum -c -; tar xzf /tmp/b-s2.tgz
ls ~/pgrace-b/case-studies/ai-code-race/samples-b
echo "PHASE 1 DONE. Disconnect the Hyper-V NIC and turn off Enhanced Session before running: bash ~/race-run-b.sh"
