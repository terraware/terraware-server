#!/usr/bin/env bash
set -euo pipefail

if [[ "$IS_CD" == true || -n "${BUILDKITE_TAG:-}" ]]; then
  exec .buildkite/scripts/test.sh
fi

# Buildkite runs one job at a time on the agent. Only the test process runs Gradle.
.buildkite/scripts/compare-openapi.sh >build/openapi.log 2>&1 &
docs=$!

result=0
.buildkite/scripts/test.sh || result=1
wait "$docs" || result=1
cat build/openapi.log
exit "$result"
