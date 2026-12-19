#!/bin/bash
# Replace only the installed sign-in helper from this disc, with the network off.
# Usage (one line): sudo bash /media/mos/ARMC_SIGNIN/update-signin.sh
# OLD is the helper from ISO-7; NEW is the reviewed helper on this disc.
set -euo pipefail
OLD=f929d7188e21b5871d242d725b324e62bb4ac1dbb4dfcc8df2cec7413a201df6
NEW=6ee138d648971a2b1910b2360036e94b201a7516c2e6f391277f4486a89cb905
DEST=/opt/armc-collector/review/signin.py
stop() { echo "STOP: $*"; exit 1; }
sha() { sha256sum "$1" | cut -d' ' -f1; }

[ "$(id -u)" = 0 ] || stop "run with sudo"
here=$(cd "$(dirname "$0")" && pwd)
for dev in /sys/class/net/*; do
    [ -e "$dev/device" ] || continue
    [ "$(cat "$dev/operstate")" = down ] || stop "$(basename "$dev") is not down; set the Hyper-V network adapter to Not connected"
done
echo "PASS network adapter is down"

[ "$(sha "$here/signin.py")" = "$NEW" ] || stop "signin.py on the disc is not the reviewed version"
current=$(sha "$DEST")
if [ "$current" = "$OLD" ]; then
    install -o root -g root -m 0644 -- "$here/signin.py" "$DEST"
elif [ "$current" != "$NEW" ]; then
    stop "installed signin.py is neither the old nor the new reviewed version"
fi
[ "$(sha "$DEST")" = "$NEW" ] || stop "installed signin.py differs after copy"
echo "PASS installed signin.py ${NEW:0:8}"

cd /
umount -l /dev/sr0 2>/dev/null || true
if findmnt /dev/sr0 >/dev/null; then
    echo "WARN disc still mounted; run: sudo umount -l /dev/sr0"
else
    echo "PASS disc unmounted. Now click Media > DVD Drive > Eject."
fi
