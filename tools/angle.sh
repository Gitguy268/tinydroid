#!/bin/bash
# angle.sh <arm64|x86_64> <folder>: ANGLE, which gives OpenGL ES through Metal: libEGL.dylib and libGLESv2.dylib out of the package of Electron, which has them ready and signs nothing for
# itself in them. The package stays in target/angle, and has to be the very one that was checked. (Electron 45 and later have no such files any more)
set -e
cd "$(dirname "$0")/.."; V=43.8.8
case $1 in
    arm64) a=arm64 h=3c6d3425e91885b5c2deecfdb97e4392040785106f10b32cc50c964cdd2203a7;;
    x86_64) a=x64 h=39630d3013bab2d913e11bdd5408fdb87de85c99c0d75544681ae216dedb8053;;
    *) sed -n '2s/^# \([^:]*\):.*/\1/p' "$0"; exit 2;;
esac
Z=target/angle/electron-v$V-darwin-$a.zip; mkdir -p target/angle "$2"
[ -f "$Z" ] || { curl -fsSL --retry 3 -o "$Z.part" "https://github.com/electron/electron/releases/download/v$V/${Z##*/}"; mv "$Z.part" "$Z"; }
echo "$h  $Z" | shasum -a 256 -c --quiet || { rm -f "$Z"; exit 1; }
unzip -qoj "$Z" '*/Versions/A/Libraries/libEGL.dylib' '*/Versions/A/Libraries/libGLESv2.dylib' -d "$2"
