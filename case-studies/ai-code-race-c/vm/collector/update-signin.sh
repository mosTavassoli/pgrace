#!/bin/bash
# Replace only the reviewed collector helper files from this disc, with the network off.
# Usage (one line): sudo bash /mnt/s8/update-signin.sh
# FILES: name, hash that may already be installed (or "absent"), reviewed hash on this disc.
set -euo pipefail
FILES="
signin.py 8bdfe4fe45fe7f1a1fd505d312f7219cbdd3f4f3270a66b2d8d9940f72cfab9f ca0233271df31499fc653a73d6bf69e3e20971899c70da1a307eb086ede65e86
practice.py absent 154aa413663889d088917db251ac0fa519496adfdb4d62c7deb9d73db5ad511b
models.json absent 69e8f7b54cd0591fbe413f15e2fd8be15350fae22a7b734839d79821d60398cb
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
