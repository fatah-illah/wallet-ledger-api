#!/usr/bin/env bash
# Dev container / Codespaces: start the stack on every container start.
# The docker-in-docker feature starts dockerd in the background, so wait for it first.
set -euo pipefail
cd "$(dirname "$0")/.."

for _ in $(seq 1 60); do
  docker info >/dev/null 2>&1 && break
  sleep 1
done
docker info >/dev/null 2>&1 || { echo "start-stack: the Docker daemon did not start" >&2; exit 1; }

docker compose up --build -d --wait
echo "API ready on port 8080. Swagger UI: /swagger-ui.html"
