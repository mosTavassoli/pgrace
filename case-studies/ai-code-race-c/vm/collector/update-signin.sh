#!/bin/bash
# Replace only the reviewed collector helper files from this disc, with the network off.
# Usage (one line): sudo bash /mnt/s8/update-signin.sh
# FILES: name, hash that may already be installed (or "absent"), reviewed hash on this disc.
set -euo pipefail
FILES="
signin.py 1110553bef574fe7b0c241c011e929936ae37afb9f3a78f17a5c6f0ff2f3e55b 2a0f71e5dc7bee685482c10ee56b111b82018e5f8b36f5bf32de3bad7b05d488
practice.py 3fca7758d40d4f2ad7f8c64b4adc4dc909d9f90ed76ffd01ab828a28a191230c 3fca7758d40d4f2ad7f8c64b4adc4dc909d9f90ed76ffd01ab828a28a191230c
models.json 60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e 60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e
PROMPT.txt 74d5662179b0b98722ee3839562698f1a0a002c4cb7590ed0766407fd9aef503 74d5662179b0b98722ee3839562698f1a0a002c4cb7590ed0766407fd9aef503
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
