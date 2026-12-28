#!/usr/bin/env bash
# Build all GitHub release assets. Keep the universal name compatible with existing TV updaters.
set -euo pipefail
cd "$(dirname "$0")"
case "${1:-release}" in
  release) variant=release; version_key=versionName ;;
  beta) variant=beta; version_key=betaName ;;
  *) echo "Usage: bash distribution-apks.sh [release|beta]" >&2; exit 2 ;;
esac
version=$(sed -n "s/^$version_key = \"\\(.*\\)\"/\\1/p" gradle/libs.versions.toml)
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$ ]]
./gradlew -PlobbycardApkSplits=true ":app:assemble${variant^}"
src="app/build/outputs/apk/$variant"
out="app/build/distribution/$version"
mkdir -p "$out"
for abi in universal arm64-v8a armeabi-v7a x86 x86_64; do
  apk="$src/app-$abi-$variant.apk"
  if [[ ! -s "$apk" ]]; then
    echo "Missing signed $abi APK. Check signing configuration." >&2
    exit 1
  fi
  suffix="-$abi"
  if [[ $abi == universal ]]; then suffix=""; fi
  cp "$apk" "$out/lobbycard-$version$suffix.apk"
done
sha256sum "$out"/lobbycard-"$version"*.apk
