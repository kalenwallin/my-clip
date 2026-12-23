#!/bin/sh
# Renders logo.svg for both apps. Needs librsvg.
set -eu
cd "$(dirname "$0")"
# A wider view box leaves space around the mark.
render() {
  box=$1; size=$2; shift 2
  sed "s/viewBox=\"0 0 400 400\"/viewBox=\"$box\"/" logo.svg | rsvg-convert -w "$size" -h "$size" "$@"
}
render '-110 -100 632 632' 1024 -b '#14120d' -o icon.png
render '-207 -200 814 814' 1024 -o launcher-foreground.png
render '0 0 400 400' 192 -o mark.png

# macOS icons are a rounded square with a margin.
set=$(mktemp -d)/AppIcon.iconset
mkdir -p "$set"
inner=$(sed '1d;$d' logo.svg)
printf '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024"><rect x="100" y="100" width="824" height="824" rx="186" fill="#14120d"/><g transform="translate(207 199) scale(1.5)">%s</g></svg>' "$inner" > "$set/../icon.svg"
for size in 16 32 128 256 512; do
  rsvg-convert -w $size -h $size "$set/../icon.svg" -o "$set/icon_${size}x$size.png"
  rsvg-convert -w $((size * 2)) -h $((size * 2)) "$set/../icon.svg" -o "$set/icon_${size}x$size@2x.png"
done
iconutil -c icns "$set" -o ../mac/AppIcon.icns
