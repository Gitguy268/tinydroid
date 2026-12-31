#!/bin/bash
# open.sh <folder with APKs>...: opens each app on a new device with the network, leaves it alone for some seconds and prints what came of it: which window it shows, how much memory the program takes and what went wrong.
# It touches nothing, because these are apps that people use. P=<profile> SYS=<image> O=<folder for pictures and logs> WAIT=<ms> ARGS=<more options>
cd "$(dirname "$0")/.."; M=target/${P:-quick}/tinydroid; S=${SYS:-image}; O=${O:-target/open}; mkdir -p "$O"
W='uncaught in|FATAL EXC|Crash\(|panicked|Fatal signal|stood still for [0-9]{4,}|does not answer|verify:|UnsatisfiedLink|NoSuchMethodError|NoClassDefFound'
for a in $(find "$@" -name '*.apk' | sort); do
  p=$(basename "$a" .apk); T=$(mktemp -d)
  timeout 60 "$M" --sys "$S" --data "$T" --net --no-adb --no-stats --log 4 ${ARGS} --script "wait 2000; idle ${WAIT:-8000}; shot $O/$p.png; mem" "$a" > "$O/$p.log" 2>&1; c=$?
  bad=$(grep -aEc "$W" "$O/$p.log"); printf '%-46s exit %-3s %s\n' "$p" $c "$([ "$bad" = 0 ] && echo "nothing wrong" || echo "$bad lines: $(grep -aEm1 "$W" "$O/$p.log" | cut -c1-170)")"; rm -rf "$T"
done
