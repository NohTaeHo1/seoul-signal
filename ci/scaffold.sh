#!/usr/bin/env bash
# Scaffold the official Kotlin template with the Solana Mobile CLI (required by the Seeker track rules).
# The CLI may ask questions; we try non-interactive forms first and log everything.
set -u
mkdir -p out work
cd work
TPL="gh:solana-mobile/templates/mobile/kotlin-compose-minimal"
NAME="${APP_NAME:-probeapp}"
export CI=true
found=""
try() {
  echo "=== try: $*" | tee -a ../out/scaffold.log
  timeout 300 "$@" < /dev/null >> ../out/scaffold.log 2>&1
  echo "exit: $?" | tee -a ../out/scaffold.log
  local g
  g=$(find . -maxdepth 3 -name gradlew -not -path '*/node_modules/*' | head -n 1)
  if [ -n "$g" ]; then found=$(dirname "$g"); return 0; fi
  return 1
}
npx --yes solana-mobile@latest --help >> ../out/scaffold.log 2>&1 || true
npx --yes solana-mobile@latest create --help >> ../out/scaffold.log 2>&1 || true
# same form as Solana Mobile's own templates CI (.github/actions/solana-mobile-create): name + template skip the prompts
try npx -y solana-mobile@latest create "$NAME" --package-manager npm --template "$TPL" --skip-git \
  || try npx -y solana-mobile@latest create "$NAME" --template "$TPL" --skip-git --skip-install \
  || true
if [ -z "$found" ]; then
  echo "=== CLI did not produce a project, falling back to a plain copy of the template" | tee -a ../out/scaffold.log
  git clone --depth 1 https://github.com/solana-mobile/templates.git tpl >> ../out/scaffold.log 2>&1
  cp -r tpl/mobile/kotlin-compose-minimal "$NAME"
  found="./$NAME"
  echo "scaffold_method=copy" > ../out/scaffold_method.txt
else
  echo "scaffold_method=cli" > ../out/scaffold_method.txt
fi
appdir="$(cd "$found" && pwd)"
echo "$appdir" > ../out/app_dir.txt
echo "app dir: $appdir"
cat ../out/scaffold_method.txt
# keep the scaffolded sources (without build output) so the real repo can start from the exact CLI output
tar --exclude='./build' --exclude='./app/build' --exclude='./.gradle' -czf ../out/scaffold.tgz -C "$appdir" .
grep -rn "applicationId\|namespace" "$appdir/app/build.gradle.kts" | tee -a ../out/scaffold.log
tail -n 40 ../out/scaffold.log
