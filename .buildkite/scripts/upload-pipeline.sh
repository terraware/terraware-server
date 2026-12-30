#!/usr/bin/env bash
#
# Upload a pipeline to Buildkite. The specific pipeline that gets uploaded is controlled by
# the UPLOAD_PIPELINE_FILE environment variable.
#

set -euo pipefail

if [[ "$BUILDKITE_BRANCH" == "$BUILDKITE_PIPELINE_DEFAULT_BRANCH" ]]; then
    export BUILDKITE_GIT_DIFF_BASE="HEAD~1"
else
    base="${BUILDKITE_PULL_REQUEST_BASE_BRANCH:-$BUILDKITE_PIPELINE_DEFAULT_BRANCH}"
    # Shallow clones may not track the base branch.
    echo "--- :git: Fetch diff base $base"
    if ! git fetch -- origin "+refs/heads/$base:refs/remotes/origin/$base"; then
        echo "Warning: Could not fetch $base; change detection will use local refs." >&2
    fi
fi

pipeline_file="${UPLOAD_PIPELINE_FILE:-.buildkite/pipeline.yml}"

echo "--- :buildkite: Using pipeline file $pipeline_file"

# Keep each build's checkout separate from other upload jobs on the same agent.
export PER_BUILD_CHECKOUT_PATH="${BUILDKITE_BUILD_CHECKOUT_PATH}-build-${BUILDKITE_BUILD_NUMBER}"

echo "--- :git: Prepare per-build checkout"

find "$(dirname "$BUILDKITE_BUILD_CHECKOUT_PATH")" -maxdepth 1 -type d \
    -name "$(basename "$BUILDKITE_BUILD_CHECKOUT_PATH")-build-*" -mmin +360 -exec rm -rf {} +
rm -rf "$PER_BUILD_CHECKOUT_PATH"
cp -a "$BUILDKITE_BUILD_CHECKOUT_PATH" "$PER_BUILD_CHECKOUT_PATH"
touch "$PER_BUILD_CHECKOUT_PATH"

# Cache restore runs before install-deps.sh, on the same instance as this upload.
if command -v zstd >/dev/null; then
    export CACHE_COMPRESSION=zstd
fi

buildkite-agent pipeline upload "$pipeline_file"
