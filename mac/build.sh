#!/bin/sh
# Builds MyClip.app and installs it in /Applications. Pass --no-install to only build.
set -e
cd "$(dirname "$0")"
app=dist/MyClip.app
rm -rf "$app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
cp Info.plist "$app/Contents/"
cp AppIcon.icns "$app/Contents/Resources/"
swiftc -O -swift-version 5 -parse-as-library -target "$(uname -m)-apple-macos14.0" ./*.swift -o "$app/Contents/MacOS/MyClip"
# A stable identity keeps the pasteboard permission across rebuilds. "-" signs ad hoc.
# With several certificates, put SIGN_IDENTITY=<hash> in the git-ignored mac/signing.local.
if [ -z "$SIGN_IDENTITY" ] && [ -f signing.local ]; then . ./signing.local; fi
identity=${SIGN_IDENTITY:-$(security find-identity -v -p codesigning | awk '/Apple Development/ {print $2; exit}')}
codesign --force --options runtime --sign "${identity:--}" "$app"
if [ "$1" = "--no-install" ]; then exit; fi
pkill -x MyClip || true
# Opening the new copy fails while the old one is still quitting.
while pgrep -xq MyClip; do sleep 0.2; done
rm -rf /Applications/MyClip.app
cp -R "$app" /Applications/
open /Applications/MyClip.app
