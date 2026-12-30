#!/usr/bin/env bash
set -euo pipefail

# A pipeline-level restore can contain caches from a different wrapper release.
version=$(sed -nE 's@^distributionUrl=.*/gradle-([0-9][^/]*)-(bin|all)\.zip$@\1@p' \
    gradle/wrapper/gradle-wrapper.properties)
if [[ -z "$version" || ! -d ".gradle-home/caches/$version" ]]; then
    echo "Could not identify the active Gradle cache; skipping cleanup."
    exit 0
fi

for dir in .gradle-home/caches/[0-9]* .gradle-home/wrapper/dists/gradle-[0-9]*; do
    [[ -d "$dir" ]] || continue
    case "${dir##*/}" in
        "$version"|"gradle-$version-bin"|"gradle-$version-all") continue ;;
    esac
    echo "Removing $dir"
    rm -rf "$dir"
done
