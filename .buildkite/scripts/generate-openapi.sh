#!/usr/bin/env bash
# Gradle runs generateOpenApiDocs and test sequentially in this project.
# Start Java directly so CI can generate docs alongside tests without a second Gradle build.
set -euo pipefail

classpath=build/apidoc-classpath
if [[ ! -s "$classpath" ]]; then
  echo "Missing or empty $classpath. Run ./gradlew writeApiDocsClasspath first." >&2
  exit 1
fi

port=32109
if (: >/dev/tcp/127.0.0.1/"$port") 2>/dev/null; then
  echo "OpenAPI port $port is already in use" >&2
  exit 1
fi
java -Dspring.profiles.active=apidoc -Djava.locale.providers=SPI,CLDR \
    -Dserver.address=127.0.0.1 -Dserver.port="$port" -XX:TieredStopAtLevel=1 \
    -cp "$(<"$classpath")" com.terraformation.backend.ApplicationKt &
server=$!
trap 'kill "$server" 2>/dev/null || true; wait "$server" || true' EXIT
for ((i=0; i<90; i++)); do
  kill -0 "$server"
  if (: >/dev/tcp/127.0.0.1/"$port") 2>/dev/null; then
    break
  fi
  sleep 1
done
curl -fsS --max-time 90 "http://127.0.0.1:$port/v3/api-docs.yaml" -o openapi.yaml
yq -e '.openapi' openapi.yaml
