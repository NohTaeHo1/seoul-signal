#!/usr/bin/env bash
# Fetch the Fake Wallet APK published in the official mobile-wallet-adapter releases;
# if none is published, build it from the official sources.
set -u
mkdir -p out
REPO=solana-mobile/mobile-wallet-adapter
echo "=== releases" > out/fakewallet.log
gh release list -R "$REPO" -L 15 >> out/fakewallet.log 2>&1 || true
# known asset (mobile-wallet-adapter release v2.2.1): fakewallet-v1-debug.apk
gh release download v2.2.1 -R "$REPO" -p fakewallet-v1-debug.apk -O out/fakewallet.apk >> out/fakewallet.log 2>&1 || true
[ -s out/fakewallet.apk ] && echo "using fakewallet-v1-debug.apk from v2.2.1" | tee -a out/fakewallet.log
for tag in $(gh release list -R "$REPO" -L 15 --json tagName -q '.[].tagName' 2>/dev/null); do
  [ -s out/fakewallet.apk ] && break
  assets=$(gh release view "$tag" -R "$REPO" --json assets -q '.assets[].name' 2>/dev/null | grep -i 'fakewallet-v1.*\.apk$' || true)
  if [ -n "$assets" ]; then
    a=$(echo "$assets" | grep -i debug | head -n 1); [ -z "$a" ] && a=$(echo "$assets" | head -n 1)
    echo "using $a from $tag" | tee -a out/fakewallet.log
    gh release download "$tag" -R "$REPO" -p "$a" -O out/fakewallet.apk >> out/fakewallet.log 2>&1 && break
  fi
done
if [ ! -s out/fakewallet.apk ]; then
  echo "=== no published APK found, building fakewallet from source" | tee -a out/fakewallet.log
  git clone --depth 1 "https://github.com/$REPO.git" mwa >> out/fakewallet.log 2>&1
  cd mwa/android
  chmod +x gradlew
  ./gradlew --no-daemon :fakewallet:assembleDebug >> ../../out/fakewallet.log 2>&1
  cd ../..
  cp "$(find mwa/android/fakewallet/build/outputs/apk -name '*.apk' | head -n 1)" out/fakewallet.apk
fi
ls -la out/fakewallet.apk
tail -n 20 out/fakewallet.log
