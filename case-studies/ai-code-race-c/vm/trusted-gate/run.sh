#!/usr/bin/env bash
# Trust-gate-only bootstrap. No provider tooling, sign-ins, or generated code.
set -euo pipefail
umask 077
export LC_ALL=C
unset BASH_ENV ENV TAR_OPTIONS

die() { echo "STOP: $*" >&2; exit 1; }
case ${1:-} in
  --check-input|--trusted-vm) [ "$#" -eq 1 ] || die "expected one argument" ;;
  *) die "use --check-input, or --trusted-vm inside the fresh guest only" ;;
esac
bundle=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd -- "$bundle"
for f in SHA256SUMS run.sh fixture.commit fixture.tar.gz; do
  [ -f "$f" ] && [ ! -L "$f" ] || die "missing or non-regular bundle member: $f"
done
sha256sum --strict -c SHA256SUMS
revision=$(cat fixture.commit)
[ "$revision" = f902924bc8f531c86f883b046d2c54847f0113e5 ] || die "fixture is not the reviewed f902924 revision"
echo "Fixture commit: $revision"
[ "$1" != --check-input ] || exit 0

# These are observations inside the guest, not proof of the Hyper-V settings.
# Before running, the owner verifies the checkpoint, network and sharing settings.
[ "$(id -u)" -ne 0 ] || die "run as the guest administrator, not root"
. /etc/os-release
[ "$ID:$VERSION_ID:$(uname -m)" = ubuntu:22.04:x86_64 ] || die "requires x86_64 Ubuntu 22.04"
[ "$(systemd-detect-virt)" = microsoft ] || die "requires a Hyper-V guest"
[ "$(nproc)" -eq 4 ] || die "C3 requires four guest CPUs"
mounts=$(findmnt -rn -o FSTYPE)
if grep -qiEx '9p|cifs|smb3|vboxsf|fuse\.vmhgfs' <<< "$mounts"; then
  die "a host share appears to be mounted"
fi

operator=$(id -un)
[[ $operator =~ ^[a-z_][a-z0-9_-]*$ && $HOME == "/home/$operator" ]] || die "expected a local guest administrator"
for reserved in runner collector; do
  if getent passwd "$reserved" >/dev/null; then die "$reserved already exists; use the fresh guest"; fi
done
for p in "$HOME/armc" "$HOME/.m2" /opt/armc /opt/armc-tools /var/lib/armc /srv/armc-evidence \
    /etc/docker/daemon.json /var/lib/docker /var/lib/containerd; do
  [ ! -e "$p" ] && [ ! -L "$p" ] || die "$p already exists; do not overwrite a prior setup"
done
if command -v docker >/dev/null; then die "Docker already installed; use the fresh guest"; fi
sudo -v

base="$HOME/armc"
mkdir -m 0700 -- "$base" "$base/downloads" "$base/fixture"
evidence="$base/trusted-gate"
mkdir -m 0700 -- "$evidence"
exec > >(tee -a "$evidence/setup.log") 2>&1
printf 'UTC: %s\nGuest: %s\nKernel: %s\nCPU: %s\nFixture: %s\n' \
  "$(date -u +%FT%TZ)" "$PRETTY_NAME" "$(uname -r)" "$(nproc)" "$revision"
cp -- SHA256SUMS fixture.commit "$evidence/"
tar -xzf fixture.tar.gz -C "$base/fixture" --no-same-owner --no-same-permissions
fixture="$base/fixture/case-studies/ai-code-race-c"
[ -f "$fixture/pom.xml" ] || die "fixture has no POM"

echo 'Installing Ubuntu prerequisites and downloading pinned tool archives.'
sudo apt-get update
sudo apt-get install -y --no-install-recommends ca-certificates curl uidmap dbus-user-session slirp4netns nftables
cd "$base/downloads"
download() {
  local url=$1 file=$2 sum=$3 check=$4
  curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location "$url" -o "$file"
  printf '%s  %s\n' "$sum" "$file" | "$check" --strict -c -
  sha256sum "$file" >> "$evidence/installers.sha256"
}
download \
  'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13_9.tar.gz' \
  jdk.tar.gz d7f5d5cf865a2902b70ff549b97586a7d3f234e016f041ab447ea740c7d66d1c sha256sum
download \
  'https://archive.apache.org/dist/maven/maven-3/3.9.11/binaries/apache-maven-3.9.11-bin.tar.gz' \
  maven.tar.gz bcfe4fe305c962ace56ac7b5fc7a08b87d5abd8b7e89027ab251069faebee516b0ded8961445d6d91ec1985dfe30f8153268843c89aa392733d1a3ec956c9978 sha512sum

# Exact Jammy/amd64 artifacts from Docker's published stable package index.
docker_repo=https://download.docker.com/linux/ubuntu/dists/jammy/pool/stable/amd64
dver=29.10.2-1~ubuntu.22.04~jammy
cver=2.4.3-1~ubuntu.22.04~jammy
download "$docker_repo/docker-ce_${dver}_amd64.deb" docker-ce.deb \
  b4a492564bc5864f6e70aa7df2eaf91b0481e73d24d72c3286bcb7d2c4312b58 sha256sum
download "$docker_repo/docker-ce-cli_${dver}_amd64.deb" docker-ce-cli.deb \
  ad4fac9c94958f6fda6fa4b9e8ccb1afe2ecf0598c139caf6f111fc1a013e8c3 sha256sum
download "$docker_repo/docker-ce-rootless-extras_${dver}_amd64.deb" docker-ce-rootless-extras.deb \
  933c7edb2ae1a39bfd3152c116bdc70a75a376ed5361bc839de3b933da65f8c1 sha256sum
download "$docker_repo/containerd.io_${cver}_amd64.deb" containerd.deb \
  e49e757d3a1024951bf178edaff37f99d04bfe668700a02c989ffe63dfe17f4f sha256sum

# Install from a private root-owned copy. Never add runner or collector to docker.
sudo install -d -m 0755 /var/lib/armc
sudo install -d -m 0700 /var/lib/armc/bootstrap
sudo install -m 0644 -- docker-ce.deb docker-ce-cli.deb docker-ce-rootless-extras.deb containerd.deb /var/lib/armc/bootstrap/
sudo install -d -m 0755 /opt/armc /opt/armc-tools /etc/docker
printf '%s\n' '{"ip":"127.0.0.1"}' | sudo tee /etc/docker/daemon.json >/dev/null
sudo apt-get install -y --no-install-recommends \
  /var/lib/armc/bootstrap/docker-ce.deb /var/lib/armc/bootstrap/docker-ce-cli.deb \
  /var/lib/armc/bootstrap/docker-ce-rootless-extras.deb /var/lib/armc/bootstrap/containerd.deb
sudo systemctl is-active --quiet docker
dpkg-query -W -f='${Package} ${Version}\n' docker-ce docker-ce-cli docker-ce-rootless-extras containerd.io \
  | tee "$evidence/docker-packages.txt"
for package in docker-ce docker-ce-cli docker-ce-rootless-extras; do
  [ "$(dpkg-query -W -f='${Version}' "$package")" = "5:$dver" ] || die "unexpected $package version"
done
[ "$(dpkg-query -W -f='${Version}' containerd.io)" = "$cver" ] || die "unexpected containerd.io version"

sudo sh -c 'umask 022
    tar -xzf jdk.tar.gz -C /opt/armc-tools --no-same-owner --no-same-permissions &&
    tar -xzf maven.tar.gz -C /opt/armc-tools --no-same-owner --no-same-permissions'
sudo tee /opt/armc/tools-env.sh >/dev/null <<'EOF'
export JAVA_HOME=/opt/armc-tools/jdk-21.0.13+9
export PATH="$JAVA_HOME/bin:/opt/armc-tools/apache-maven-3.9.11/bin:/usr/bin:/bin"
export TESTCONTAINERS_RYUK_DISABLED=true
EOF
sudo chmod 0644 /opt/armc/tools-env.sh
. /opt/armc/tools-env.sh
java -version 2>&1 | tee "$evidence/java-version.txt"
grep -qF '21.0.13+9' "$evidence/java-version.txt" || die "unexpected Java build"
mvn -v >"$evidence/maven-version.txt"
cat "$evidence/maven-version.txt"
grep -qF 'Apache Maven 3.9.11' "$evidence/maven-version.txt" || die "unexpected Maven build"

chmod 0700 -- "$HOME"
sudo usermod -aG docker "$operator"
sudo install -m 0600 -- "$bundle/fixture.tar.gz" /var/lib/armc/armc-fixture.tar.gz
sudo install -m 0600 -- "$bundle/fixture.commit" /var/lib/armc/fixture.commit
cd -- "$fixture"

echo 'Running the full trusted gate. There is no model request in this step.'
gate_rc=0
sg docker -c 'env -i HOME="$HOME" USER="$USER" LOGNAME="$LOGNAME" LANG=C.UTF-8 PATH=/usr/bin:/bin sh -c '"'"'
    . /opt/armc/tools-env.sh
    mvn -B "-Dtest=BookingGateTest#hostGate" "-DarmCGate=true" test
'"'"'' >"$evidence/maven.log" 2>&1 || gate_rc=$?
shopt -s nullglob
gates=(target/gate-*)
if [ "${#gates[@]}" -eq 1 ]; then cp -a -- "${gates[0]}" "$evidence/"; fi
printf 'Maven exit: %s\n' "$gate_rc"
[ "$gate_rc" -eq 0 ] && [ "${#gates[@]}" -eq 1 ] || die "VM gate stopped; preserve $evidence"
grep -qx 'Host gate passed' "${gates[0]}/raw.log" || die "VM gate did not pass; preserve $evidence"
grep '^gate ' "${gates[0]}/raw.log"
printf 'operator-setup-done\n' | sudo tee /var/lib/armc/phase >/dev/null
sudo chmod 0644 /var/lib/armc/phase
echo "Trusted gate passed. Evidence: $evidence"
echo "STOP HERE. No provider sign-in or collection is authorized by this bundle."
