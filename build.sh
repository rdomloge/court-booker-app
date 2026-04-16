#!/bin/bash
set -e

# Configuration
IMAGE_NAME="court-booker"
REGISTRY="${REGISTRY:-}"  # e.g. "docker.io/yourusername" or a private registry
TAG="${TAG:-latest}"
PLATFORMS="linux/amd64,linux/arm64,linux/arm/v7"

FULL_IMAGE="${IMAGE_NAME}:${TAG}"
if [ -n "$REGISTRY" ]; then
    FULL_IMAGE="${REGISTRY}/${IMAGE_NAME}:${TAG}"
fi

echo "Building ${FULL_IMAGE} for platforms: ${PLATFORMS}"

# Ensure buildx builder exists
BUILDER_NAME="court-booker-builder"
if ! docker buildx inspect "$BUILDER_NAME" > /dev/null 2>&1; then
    echo "Creating buildx builder: ${BUILDER_NAME}"
    docker buildx create --name "$BUILDER_NAME" --use
else
    docker buildx use "$BUILDER_NAME"
fi

# Build and push multi-arch image
docker buildx build \
    --platform "$PLATFORMS" \
    --tag "$FULL_IMAGE" \
    --push \
    .

echo ""
echo "Successfully built and pushed: ${FULL_IMAGE}"
echo "Platforms: ${PLATFORMS}"
