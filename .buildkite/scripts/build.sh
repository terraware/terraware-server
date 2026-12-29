#!/usr/bin/env bash
set -euo pipefail

.buildkite/scripts/install-deps.sh --java --libatomic

echo "--- :gradle: Build code"

# We don't care about build caches from previous runs.
if [ -d "$GRADLE_USER_HOME/caches/build-cache-1" ]; then
    rm -rf "$GRADLE_USER_HOME/caches/build-cache-1"
fi

./gradlew downloadDependencies installYarnDependencies generateJooqClasses spotlessCheck testClasses
