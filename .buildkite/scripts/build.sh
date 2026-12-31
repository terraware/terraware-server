#!/usr/bin/env bash
set -euo pipefail

.buildkite/scripts/install-deps.sh --java --libatomic

# We don't care about build caches from previous runs.
if [ -d "$GRADLE_USER_HOME/caches/build-cache-1" ]; then
    rm -rf "$GRADLE_USER_HOME/caches/build-cache-1"
fi

echo "--- :gradle: Check style, compile tests and assemble"
./gradlew --console=plain \
    downloadDependencies \
    installYarnDependencies \
    generateJooqClasses \
    spotlessCheck \
    detekt \
    detektConventions \
    testClasses \
    assemble \
    writeApiDocsClasspath
