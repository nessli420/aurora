#!/bin/sh
# builds, runs or packages the macOS desktop app without an android sdk
# usage: desktop/packaging/mac/build.sh [run|dmg|test|app]
set -e
cd "$(dirname "$0")/../../.."

is21() { [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | head -1 | grep -q '"21[."]'; }

# java_home falls back to any jdk when 21 is missing, so every candidate is checked
if ! is21 "$JAVA_HOME"; then
    JAVA_HOME=""
    for candidate in "$(/usr/libexec/java_home -v 21 2>/dev/null)" \
        /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
        /usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home; do
        if is21 "$candidate"; then JAVA_HOME=$candidate; break; fi
    done
fi
if [ -z "$JAVA_HOME" ]; then
    echo "Aurora needs JDK 21. Install it with: brew install --cask temurin@21" >&2
    exit 1
fi
export JAVA_HOME

case "${1:-run}" in
    run) task=":desktop:run" ;;
    app|dmg) task=":desktop:createDistributable" ;;
    test) task=":core:test :desktop:test" ;;
    *) echo "usage: desktop/packaging/mac/build.sh [run|dmg|test|app]" >&2; exit 2 ;;
esac

# shellcheck disable=SC2086
sh ./gradlew -Paurora.desktopOnly=true $task
case "$1" in app|dmg) ;; *) exit 0 ;; esac

# one certificate for every build keeps the keychain and privacy permissions; without it the app stays ad-hoc signed
out=desktop/build/compose/binaries/main
app=$out/app/Aurora.app
identity=${SIGN_IDENTITY:-Aurora Release}
if security find-identity -p codesigning | grep -qF "\"$identity\""; then
    codesign --force --deep --sign "$identity" "$app"
    codesign --verify --deep --strict "$app"
    echo "Signed with: $identity"
else
    echo "No \"$identity\" certificate in the keychain, so the app is ad-hoc signed" >&2
    identity=
fi
[ "$1" = dmg ] || exit 0

version=$(sed -n 's/^versionName=//p' version.properties)
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
cp -R "$app" "$stage/"
ln -s /Applications "$stage/Applications"
# the window's size, icon places and background; finder finds the picture by the volume and file name, so keep both
cp desktop/packaging/mac/dmg-background.tiff "$stage/.background.tiff"
cp desktop/packaging/mac/dmg.DS_Store "$stage/.DS_Store"
mkdir -p "$out/dmg"
hdiutil create -volname Aurora -srcfolder "$stage" -ov -format UDZO "$out/dmg/Aurora-$version.dmg" >/dev/null
[ -z "$identity" ] || codesign --force --sign "$identity" "$out/dmg/Aurora-$version.dmg"
echo "$out/dmg/Aurora-$version.dmg"
