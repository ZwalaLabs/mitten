#!/bin/bash
# Makes Mitten's release signing key, once, for a maintainer to run in their own terminal.
# keytool asks for the password itself; this script reads it again only hidden, hands it to keytool through an
# environment variable (never a command line), and writes it nowhere except release.properties (mode 600), and only if you say yes.
# Usage: scripts/make-keystore.sh
set -euo pipefail
set +x
umask 077

DIR="$HOME/.config/mitten"
STORE="$DIR/mitten-release.p12"
PROPS="$DIR/release.properties"
ALIAS=mitten
DNAME="${MITTEN_DNAME:-CN=Mitten, O=askmitten.com}"

# A .properties value: backslashes double, and leading spaces or tabs need a backslash or Properties drops them. Gradle
# reads the file as UTF-8. Bash builtins only, so the value never reaches another process's command line.
prop_escape() {
  local v=${1//\\/\\\\} out=""
  while [[ "$v" == [[:blank:]$'\f']* ]]; do out+="\\${v:0:1}"; v=${v:1}; done
  printf '%s' "$out$v"
}

[ -t 0 ] || { echo "run this in a terminal: it asks for a password" >&2; exit 1; }
if ! command -v keytool >/dev/null 2>&1; then
  JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17 2>/dev/null || true)}"
  PATH="${JAVA_HOME:+$JAVA_HOME/bin:}$PATH"
  command -v keytool >/dev/null 2>&1 || { echo "keytool not found; install JDK 17 or set JAVA_HOME" >&2; exit 1; }
fi
if [ -e "$STORE" ]; then
  echo "$STORE already exists. This script never replaces a release key: a new key means phones can't update to the next release." >&2
  echo "To see its fingerprint: keytool -list -v -keystore \"$STORE\" -alias $ALIAS" >&2
  exit 1
fi

mkdir -p "$DIR"
chmod 700 "$DIR"
echo "Making $STORE (RSA 4096, valid about 27 years, alias $ALIAS, \"$DNAME\")."
echo "keytool asks for a new password twice. Use a long one and keep it in your password manager."
keytool -genkeypair -keystore "$STORE" -storetype PKCS12 -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 10000 -dname "$DNAME"
chmod 600 "$STORE"

pass_ok=0
for _ in 1 2 3; do
  IFS= read -rsp "Type the password once more, to check it and print the fingerprint (hidden): " MITTEN_KS_PASS
  echo
  export MITTEN_KS_PASS
  if keytool -list -keystore "$STORE" -storetype PKCS12 -storepass:env MITTEN_KS_PASS >/dev/null 2>&1; then pass_ok=1; break; fi
  echo "That password doesn't open the keystore."
done
if [ "$pass_ok" != 1 ]; then
  unset MITTEN_KS_PASS
  echo "The keystore is made, but the fingerprint wasn't printed. Print it later with: keytool -list -v -keystore \"$STORE\" -alias $ALIAS" >&2
  exit 1
fi

sha=$(keytool -list -v -keystore "$STORE" -storetype PKCS12 -alias "$ALIAS" -storepass:env MITTEN_KS_PASS | sed -n 's/^[[:space:]]*SHA256: //p' | head -n 1)
echo
echo "Signing certificate SHA-256: $sha"
echo "Put this on askmitten.com and in release notes so people can check an APK came from you."
echo

save=n
if [ -e "$PROPS" ]; then
  echo "$PROPS already exists; leaving it alone. Point its storeFile at $STORE yourself if it should use this key."
else
  read -rp "Save the password in $PROPS (mode 600) so release builds sign without asking? [y/N] " save
  if [[ "$save" =~ ^[Yy] ]]; then
    escaped=$(prop_escape "$MITTEN_KS_PASS")
    {
      printf 'storeFile=%s\n' "$(prop_escape "$STORE")"
      printf 'keyAlias=%s\n' "$ALIAS"
      printf 'storePassword=%s\n' "$escaped"
      # PKCS12 has one password for the store and the key.
      printf 'keyPassword=%s\n' "$escaped"
    } > "$PROPS"
    unset escaped
    echo "Saved $PROPS (mode $(stat -f %Lp "$PROPS" 2>/dev/null || stat -c %a "$PROPS"))."
  else
    printf 'storeFile=%s\nkeyAlias=%s\n' "$(prop_escape "$STORE")" "$ALIAS" > "$PROPS"
    echo "Saved $PROPS without the password; scripts/release.sh will ask for it each time."
  fi
  chmod 600 "$PROPS"
fi
unset MITTEN_KS_PASS

cat <<EOF

BACK IT UP NOW. Copy $STORE and its password to two places that aren't this laptop
(for example an encrypted USB stick and your password manager). If this key is lost, no phone can update Mitten
in place again: everyone would have to uninstall, losing their one-time tasks, routines, rules and memory,
and install a new app.
Never commit it, upload it to GitHub, or send it to anyone.
EOF
