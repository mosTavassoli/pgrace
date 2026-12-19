#!/bin/bash
# Replace only the reviewed collector helper files from this disc, with the network off.
# Usage (one line): sudo bash /mnt/s8/update-signin.sh
# FILES: name, hash that may already be installed (or "absent"), reviewed hash on this disc.
set -euo pipefail
FILES="
signin.py 6ee138d648971a2b1910b2360036e94b201a7516c2e6f391277f4486a89cb905 8bdfe4fe45fe7f1a1fd505d312f7219cbdd3f4f3270a66b2d8d9940f72cfab9f
practice.py absent 154aa413663889d088917db251ac0fa519496adfdb4d62c7deb9d73db5ad511b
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
