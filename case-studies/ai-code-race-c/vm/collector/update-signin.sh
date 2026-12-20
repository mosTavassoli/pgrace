#!/bin/bash
# Replace only the reviewed collector helper files from this disc, with the network off.
# Usage (one line): sudo bash /mnt/s8/update-signin.sh
# FILES: name, hash that may already be installed (or "absent"), reviewed hash on this disc.
set -euo pipefail
FILES="
signin.py a4796d3aa42613094768c03bf7e29698d5186e8593436ebb0c66426551b21633 f5986c566524801c9606ae04f5ac721b77d494395325bc6e7982fba5d315dd03
practice.py 0514f168003e190d19f398d65ac6bb87b646221f253b9cd81a6ed8dfaac1ef77 e77e05758664c42b6af8422e905774e10f710d7fffb5c10ff5f864931b75b8e5
models.json 60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e 60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e
PROMPT.txt absent 74d5662179b0b98722ee3839562698f1a0a002c4cb7590ed0766407fd9aef503
"
DEST=/opt/armc-collector/review
stop() { echo "STOP: $*"; exit 1; }
sha() { sha256sum "$1" | cut -d' ' -f1; }

[ "$(id -u)" = 0 ] || stop "run with sudo"
here=$(cd "$(dirname "$0")" && pwd)
for dev in /sys/class/net/*; do
    [ -e "$dev/device" ] || continue
    [ "$(cat "$dev/operstate")" = down ] || stop "$(basename "$dev") is not down; set the Hyper-V network adapter to Not connected"
done
echo "PASS network adapter is down"

# Check everything before changing anything.
while read -r name old new; do
    [ -n "$name" ] || continue
    [ "$(sha "$here/$name")" = "$new" ] || stop "$name on the disc is not the reviewed version"
    if [ -e "$DEST/$name" ] || [ -L "$DEST/$name" ]; then
        [ -f "$DEST/$name" ] && [ ! -L "$DEST/$name" ] || stop "installed $name is not a regular file"
        cur=$(sha "$DEST/$name")
        [ "$cur" = "$old" ] || [ "$cur" = "$new" ] || stop "installed $name is neither the expected old nor the new version"
    else
        [ "$old" = absent ] || stop "installed $name is missing"
    fi
done <<< "$FILES"

while read -r name old new; do
    [ -n "$name" ] || continue
    install -o root -g root -m 0644 -- "$here/$name" "$DEST/$name"
    [ "$(sha "$DEST/$name")" = "$new" ] || stop "installed $name differs after copy"
    echo "PASS installed $name ${new:0:8}"
done <<< "$FILES"

cd /
umount -l /dev/sr0 2>/dev/null || true
if findmnt /dev/sr0 >/dev/null; then
    echo "WARN disc still mounted; run: sudo umount -l /dev/sr0"
else
    echo "PASS disc unmounted. Now click Media > DVD Drive > Eject."
fi
