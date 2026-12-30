#!/usr/bin/env bash
set -euo pipefail

echo "+++ :openapi: Diff OpenAPI docs against staging"
if [[ -s staging.yaml ]]; then
  for f in openapi.yaml staging.yaml; do
    yq -i '
      .info.version = null |
      .servers[0].url = null |
      .components.securitySchemes.openId.openIdConnectUrl = null' "$f"
  done

  # Indent the diff output so the "---" in the diff header isn't treated as a section header.
  diff -u staging.yaml openapi.yaml | sed 's/^/ /' || [[ $? == 1 ]]
else
  echo "Unable to fetch OpenAPI schema from staging"
fi
