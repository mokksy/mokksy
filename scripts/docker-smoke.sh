#!/bin/bash
# Builds the Docker image for this machine from the Linux archives in <dir> and checks that the server runs in it.
# Usage: bash scripts/docker-smoke.sh <dir> <version>
set -euxo pipefail
dir=$1 version=$2
image=mokksy-smoke

docker buildx build --load -t "$image" -f docker/Dockerfile "$dir"
[ "$(docker run --rm "$image" --version)" = "mokksy $version" ]

id=$(docker run -d -p 127.0.0.1::4242 "$image")
trap 'docker logs "$id"; docker rm -f "$id" >/dev/null' EXIT
curl -fsS --retry 10 --retry-delay 1 --retry-all-errors "http://$(docker port "$id" 4242/tcp)/__mokksy/health"
echo
