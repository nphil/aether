#!/usr/bin/env bash
# Fails if the configured brand name appears hardcoded outside brand/, docs/, or build config.
set -euo pipefail
cd "$(dirname "$0")/.."
name="$(sed -n 's/^name=//p' brand/brand.properties)"
[ -n "$name" ] || { echo "brand/brand.properties has no name" >&2; exit 2; }
if grep -rIiwn --fixed-strings "$name" android/ \
	--exclude-dir=build --exclude-dir=.gradle --exclude-dir=.kotlin \
	--exclude-dir=assets \
	--exclude="proguard-rules.pro" --exclude="themes.xml"; then
	echo "Brand name '$name' found hardcoded in android/ (use BuildConfig / @string/app_name instead)" >&2
	exit 1
fi
echo "brand check ok ($name)"
