#!/bin/bash
# Builds the signed release APK for the version in android/gradle.properties, checks it, and prints the command that
# publishes it on GitHub Releases. It publishes nothing itself.
# Usage: scripts/release.sh        (on origin/main, with mitten.version raised in android/gradle.properties)
# ALLOW_DIRTY=1, ALLOW_NOT_MAIN=1, ALLOW_NO_PROXY=1 and ALLOW_NO_POSTHOG=1 each skip a check for a test build, which prints no
# publish command.
set -euo pipefail
set +x
cd "$(dirname "$0")/.."
export JAVA_HOME="${MITTEN_JAVA_HOME:-${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
PROPS="${MITTEN_RELEASE_PROPERTIES:-$HOME/.config/mitten/release.properties}"
PIN=android/release-cert.sha256

VERSION=$(sed -n 's/^mitten\.version=//p' android/gradle.properties | tr -d '[:space:]')
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "mitten.version in android/gradle.properties must be MAJOR.MINOR.PATCH, got '$VERSION'" >&2; exit 1; }
TAG="v$VERSION"

if [ -n "$(git status --porcelain)" ] && [ "${ALLOW_DIRTY:-}" != 1 ]; then
  echo "the tree has uncommitted changes; a release must be a commit (ALLOW_DIRTY=1 to build anyway)" >&2
  exit 1
fi
if ! git fetch -q --tags origin && [ "${ALLOW_NOT_MAIN:-}" != 1 ]; then
  echo "couldn't fetch origin, so there's no telling whether this commit is origin/main (ALLOW_NOT_MAIN=1 to build anyway, for testing only)" >&2
  exit 1
fi
if [ "$(git rev-parse HEAD)" != "$(git rev-parse -q --verify refs/remotes/origin/main)" ] && [ "${ALLOW_NOT_MAIN:-}" != 1 ]; then
  echo "this commit isn't origin/main, so a release could miss what was merged there or ship what wasn't. Merge first, then build from main (ALLOW_NOT_MAIN=1 to build anyway, for testing only)." >&2
  exit 1
fi
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  echo "$TAG is already tagged. Raise mitten.version in android/gradle.properties: phones only update to a higher version." >&2
  exit 1
fi

# A release build has no other way to reach a model: without the hosted proxy it can't run a single task.
if [ "${ALLOW_NO_PROXY:-}" != 1 ]; then
  # The release build type's HOSTED_BASE, not a comment that mentions the proxy.
  if ! grep -v '^[[:space:]]*//' android/build.gradle.kts | grep -q '"HOSTED_BASE", "\\"https://api\.askmitten\.com/'; then
    echo "android/build.gradle.kts doesn't point release builds at api.askmitten.com, so a release build couldn't run tasks. Merge the hosted proxy first (ALLOW_NO_PROXY=1 builds anyway, for testing only)." >&2
    exit 1
  fi
  if ! curl -fsS -o /dev/null --max-time 15 https://api.askmitten.com/v1/models; then
    echo "https://api.askmitten.com/v1/models isn't answering, so a release build couldn't run tasks. Deploy the proxy first (ALLOW_NO_PROXY=1 builds anyway, for testing only)." >&2
    exit 1
  fi
  # A live route turns a GET away with 405; a proxy from before calls answers 404.
  transcribe=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 15 https://api.askmitten.com/v1/transcribe || true)
  if [ "$transcribe" != 405 ]; then
    echo "https://api.askmitten.com/v1/transcribe answered $transcribe, not 405, so a release build couldn't write out calls. Deploy the proxy first (ALLOW_NO_PROXY=1 builds anyway, for testing only)." >&2
    exit 1
  fi
  # The app only logs a failure here, so nobody would notice that it never tells of a newer version.
  if ! curl -fsS -o /dev/null --max-time 15 https://askmitten.com/api/release; then
    echo "https://askmitten.com/api/release isn't answering, so a release build couldn't tell anyone about a newer version. Deploy the site first (ALLOW_NO_PROXY=1 builds anyway, for testing only)." >&2
    exit 1
  fi
fi

# The password comes from release.properties or the environment; if neither has it, ask once, hidden, for this build only.
if [ -z "${MITTEN_STORE_PASSWORD:-}" ] && ! grep -q '^storePassword=.' "$PROPS" 2>/dev/null; then
  [ -t 0 ] || { echo "no keystore password in $PROPS or MITTEN_STORE_PASSWORD, and no terminal to ask in" >&2; exit 1; }
  IFS= read -rsp "Release keystore password (hidden): " MITTEN_STORE_PASSWORD
  echo
  export MITTEN_STORE_PASSWORD
  export MITTEN_KEY_PASSWORD="${MITTEN_KEY_PASSWORD:-$MITTEN_STORE_PASSWORD}"
fi

posthog=(-Pmitten.posthog.required=mitten.posthog.prod)
if [ "${ALLOW_NO_POSTHOG:-}" = 1 ]; then posthog=(); fi

# No Gradle daemon and no Kotlin compile daemon: either would inherit a password from the environment and keep it after this script exits.
(cd android && ./gradlew --no-daemon -Pkotlin.compiler.execution.strategy=in-process ${posthog[@]+"${posthog[@]}"} -q clean assembleRelease)
unset MITTEN_STORE_PASSWORD MITTEN_KEY_PASSWORD

OUT=android/build/outputs/apk/release
APK="$OUT/mitten-release.apk"
if [ ! -f "$APK" ]; then
  echo "no signed APK in $OUT: the build found no release key. Run scripts/make-keystore.sh once, or check $PROPS." >&2
  exit 1
fi

TOOLS=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)
"$TOOLS/apksigner" verify --min-sdk-version 34 "$APK"
certs=$("$TOOLS/apksigner" verify --print-certs "$APK")
signer=$(printf '%s\n' "$certs" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -n 1)
[ -n "$signer" ] || { echo "apksigner printed no signer SHA-256; refusing to write or compare the pin" >&2; exit 1; }
[ "$(printf '%s\n' "$certs" | grep -c 'certificate SHA-256 digest')" = 1 ] || { echo "expected exactly one signer" >&2; exit 1; }
badging=$("$TOOLS/aapt2" dump badging "$APK")
pkg=$(printf '%s\n' "$badging" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
code=$(printf '%s\n' "$badging" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" | head -n 1)
name=$(printf '%s\n' "$badging" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -n 1)
[ "$pkg" = com.askmitten.app ] || { echo "package is '$pkg', not com.askmitten.app" >&2; exit 1; }
[ "$name" = "$VERSION" ] || { echo "versionName is '$name', expected $VERSION" >&2; exit 1; }
printf '%s\n' "$badging" | grep -qE "^(minS|s)dkVersion:'34'" || { echo "minSdkVersion is not 34" >&2; exit 1; }
if printf '%s\n' "$badging" | grep -q application-debuggable; then echo "the APK is debuggable" >&2; exit 1; fi

# Every release must carry the same certificate, or phones refuse the update. The first release writes the pin; commit it.
signer_colons=$(printf '%s' "$signer" | tr 'a-f' 'A-F' | sed 's/../&:/g; s/:$//')
if [ -f "$PIN" ]; then
  if [ "$(tr -d '[:space:]' < "$PIN")" != "$signer_colons" ]; then
    echo "signed with $signer_colons, but $PIN pins $(cat "$PIN"). Phones won't update across keys; find the right keystore." >&2
    exit 1
  fi
else
  echo "$signer_colons" > "$PIN"
  echo "first release: wrote the certificate fingerprint to $PIN; commit it so later releases are checked against it."
fi

mkdir -p dist
# askmitten.com/dl/latest works this name out from the release's tag.
DEST="dist/mitten-$VERSION.apk"
cp "$APK" "$DEST"
sha=$(shasum -a 256 "$DEST" | cut -d' ' -f1)
commit=$(git rev-parse HEAD)
# The prompts are what Chrome, Android 15 and Play Protect showed for a sideloaded release on 9 Dec 2026 (see #57).
steps="Install on your Android phone (Android 14 and up):

1. Download mitten-$VERSION.apk. If your browser says the file might be harmful, tap **Download anyway**.
2. Open the file. If Android asks, let your browser install apps.
3. If Play Protect says it hasn't seen the app before, tap **Scan app**, then **Install**.
4. Open Mitten and follow its setup, one step at a time. Android locks one switch for apps from a file, and Mitten shows you how to unlock it."
# The pin check above is what makes the update line true: 0.0.1 went out by invite with this certificate and never got a tag.
install_note="$steps

Already have an earlier Mitten? Don't uninstall it. This installs over it and keeps your one-time tasks, routines, rules and what it remembers."

cat <<EOF

Built $DEST
  package      com.askmitten.app
  version      $name (versionCode $code)
  APK SHA-256  $sha
  signer       $signer_colons
  commit       $commit
EOF

skipped=
for flag in ALLOW_DIRTY ALLOW_NOT_MAIN ALLOW_NO_PROXY ALLOW_NO_POSTHOG; do
  if [ "${!flag:-}" = 1 ]; then skipped="$skipped $flag=1"; fi
done
if [ -n "$skipped" ]; then
  echo
  echo "WARNING: built with$skipped, so a release check was skipped. Test with this APK, don't publish it."
  exit 0
fi

cat <<EOF

To publish (not run; check the notes first):

gh release create $TAG "$DEST" --target $commit --title "Mitten $VERSION" --notes "$install_note

APK SHA-256: $sha
Signing certificate SHA-256: $signer_colons"
EOF
