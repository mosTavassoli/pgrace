#!/usr/bin/env bash
# Phase 1 (ONLINE): install tools, preload everything with the hand-written controls, fetch the samples.
set -euo pipefail
H=http://172.21.0.1:8000
echo "== 1/6 packages"; sudo apt-get update -qq; sudo apt-get install -y -qq curl ca-certificates tar >/dev/null
echo "== 2/6 docker"; command -v docker >/dev/null || curl -fsSL https://get.docker.com | sudo sh >/dev/null
sudo usermod -aG docker "$USER"
echo "== 3/6 Temurin 21.0.13+9 + Maven 3.9.11"; mkdir -p ~/tools; cd ~/tools
[ -d jdk-21.0.13+9 ] || curl -fsSL https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz | tar xz
[ -d apache-maven-3.9.11 ] || curl -fsSL https://archive.apache.org/dist/maven/maven-3/3.9.11/binaries/apache-maven-3.9.11-bin.tar.gz | tar xz
cat > ~/race-env.sh <<'EOF'
export JAVA_HOME=$HOME/tools/jdk-21.0.13+9
export PATH=$JAVA_HOME/bin:$HOME/tools/apache-maven-3.9.11/bin:$PATH
export TESTCONTAINERS_RYUK_DISABLED=true
EOF
echo "== 4/6 fixture (no samples)"; mkdir -p ~/pgrace; cd ~/pgrace
curl -fsSL $H/stage1-fixture.tar.gz -o /tmp/s1.tgz; echo "b1208ab1428122cb413e55f2a6752efc3d126ff97cb1fb0373412287c425aa1d  /tmp/s1.tgz" | sha256sum -c -; tar xzf /tmp/s1.tgz
curl -fsSL $H/race-run.sh -o ~/race-run.sh; chmod +x ~/race-run.sh
echo "== 5/6 controls (preloads Maven deps and the PostgreSQL image)"
for c in unsafe atomic; do
  sg docker -c ". ~/race-env.sh && cd ~/pgrace && mvn -B -f case-studies/ai-code-race/pom.xml test -Dsample=controls/$c" > /tmp/control-$c.log 2>&1 || { echo "CONTROL $c FAILED, see /tmp/control-$c.log"; tail -30 /tmp/control-$c.log; exit 1; }
  grep -h "Summary" ~/pgrace/results/ai-code-race/controls/$c/raw.log
done
echo "== 6/6 samples (text only, not run)"; curl -fsSL $H/stage2-samples.tar.gz -o /tmp/s2.tgz; echo "889a11ea6216636242b962093749b66fd3d48dc2bd4b8f89fbed702e277827f9  /tmp/s2.tgz" | sha256sum -c -; tar xzf /tmp/s2.tgz
ls ~/pgrace/case-studies/ai-code-race/samples
echo; echo "PHASE 1 DONE. Now DISCONNECT the VM's network (Hyper-V), then run:  bash ~/race-run.sh"