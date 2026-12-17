#!/bin/bash
# =============================================================================
# Secman — build once, push to Docker Hub AND Amazon ECR
# =============================================================================
#   export DOCKERHUB_NAMESPACE=myorg      # Docker Hub org/user
#   export AWS_REGION=eu-central-1
#   # Docker Hub login (access token, never your password), e.g. from pass-cli:
#   export DOCKERHUB_USERNAME=... DOCKERHUB_TOKEN=...
#   ./docker/publish.sh [aio|split|all]    # default: aio
#
# Optional: IMAGE_TAG (default: git short SHA), BUILD_PLATFORMS
# (default linux/amd64,linux/arm64), SKIP_ECR=1 / SKIP_HUB=1.
# One `buildx --push` per image writes every tag to every registry, so the
# Hub and ECR images are byte-identical (same digest).
# See docs/DOCKER_HUB_AND_ECR.md.
# =============================================================================
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TARGET="${1:-aio}"
TAG="${IMAGE_TAG:-$(git -C "$ROOT" rev-parse --short HEAD)}"
PLATFORMS="${BUILD_PLATFORMS:-linux/amd64,linux/arm64}"

REGISTRIES=()
if [[ -z "${SKIP_HUB:-}" ]]; then
  : "${DOCKERHUB_NAMESPACE:?Set DOCKERHUB_NAMESPACE}" "${DOCKERHUB_USERNAME:?Set DOCKERHUB_USERNAME}" "${DOCKERHUB_TOKEN:?Set DOCKERHUB_TOKEN}"
  printf '%s' "$DOCKERHUB_TOKEN" | docker login -u "$DOCKERHUB_USERNAME" --password-stdin
  REGISTRIES+=("docker.io/$DOCKERHUB_NAMESPACE")
fi
if [[ -z "${SKIP_ECR:-}" ]]; then
  : "${AWS_REGION:?Set AWS_REGION}"
  ACCOUNT_ID="${AWS_ACCOUNT_ID:-$(aws sts get-caller-identity --query Account --output text)}"
  ECR="$ACCOUNT_ID.dkr.ecr.$AWS_REGION.amazonaws.com"
  aws ecr get-login-password --region "$AWS_REGION" | docker login --username AWS --password-stdin "$ECR"
  REGISTRIES+=("$ECR")
fi
[[ ${#REGISTRIES[@]} -gt 0 ]] || { echo "Both registries skipped; nothing to do." >&2; exit 1; }

# multi-platform push needs a docker-container builder (the default driver can't)
docker buildx inspect secman-builder >/dev/null 2>&1 || docker buildx create --name secman-builder --use >/dev/null
docker buildx use secman-builder

build_push() { # <image-name> <dockerfile>
  local name="$1" file="$2" tags=()
  for r in "${REGISTRIES[@]}"; do
    if [[ "$r" != docker.io/* ]]; then
      aws ecr describe-repositories --repository-names "$name" --region "$AWS_REGION" >/dev/null 2>&1 \
        || aws ecr create-repository --repository-name "$name" --region "$AWS_REGION" \
             --image-scanning-configuration scanOnPush=true >/dev/null
    fi
    tags+=(-t "$r/$name:$TAG" -t "$r/$name:latest")
  done
  echo "[publish] $name:$TAG -> ${REGISTRIES[*]}"
  docker buildx build --platform "$PLATFORMS" -f "$ROOT/$file" "${tags[@]}" --push "$ROOT"
}

if [[ "$TARGET" == split || "$TARGET" == all ]]; then
  ( cd "$ROOT" && ./gradlew :backendng:shadowJar -x test --no-daemon )
  cp "$ROOT"/src/backendng/build/libs/*-all.jar "$ROOT/docker/backend/app.jar"
  build_push secman-backend  docker/backend/Dockerfile
  build_push secman-frontend docker/frontend/Dockerfile
fi
if [[ "$TARGET" == aio || "$TARGET" == all ]]; then
  build_push secman-aio docker/aws/Dockerfile
fi
echo "[publish] done, tag $TAG"
