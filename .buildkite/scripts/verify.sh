#!/usr/bin/env bash
set -euo pipefail

.buildkite/scripts/install-deps.sh --java --yq --libatomic

# Publishing builds run Docker in a separate step after verification.
docker=
if [[ "$IS_CD" != true && -z "${BUILDKITE_TAG:-}" ]]; then
  .buildkite/scripts/docker-build-push.sh >build/docker.log 2>&1 &
  docker=$!
fi

# Buildkite runs one job at a time on the agent. Only the test process runs Gradle.
.buildkite/scripts/generate-openapi.sh >build/openapi.log 2>&1 &
docs=$!
curl -fsS --max-time 90 https://staging.terraware.io/v3/api-docs.yaml -o staging.yaml &
staging=$!

result=0
.buildkite/scripts/test.sh || result=1
wait "$docs" || result=1
cat build/openapi.log
wait "$staging" || rm -f staging.yaml
if [[ -n "$docker" ]]; then
  wait "$docker" || result=1
  cat build/docker.log
fi
exit "$result"
