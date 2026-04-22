#!/bin/bash

set -e

# Configuration
REGISTRY="${REGISTRY:-localhost:5000}"
IMAGE_NAME="court-booker"
VERSION="${1:-latest}"
FULL_IMAGE="${REGISTRY}/${IMAGE_NAME}:${VERSION}"

# Architecture targets for Raspberry Pi k3s cluster (arm64 only - Pi 4/5)
PLATFORMS="linux/amd64,linux/arm64"

echo "🐳 Building Docker image for multiple architectures..."
echo "Image: ${FULL_IMAGE}"
echo "Platforms: ${PLATFORMS}"
echo ""

# Check if buildx is available
if ! docker buildx version &>/dev/null; then
    echo "❌ Docker buildx is not installed or not available"
    echo "Install it with: docker run --privileged --rm tonistiigi/binfmt --install all"
    exit 1
fi

# Enable buildx builder if needed
if ! docker buildx inspect &>/dev/null; then
    echo "Creating buildx builder..."
    docker buildx create --use
fi

# Build and push multi-arch image
echo "Starting build..."
docker buildx build \
    --platform "${PLATFORMS}" \
    --tag "${FULL_IMAGE}" \
    --push \
    .

echo ""
echo "✅ Build complete! Image pushed to: ${FULL_IMAGE}"
echo ""
echo "Next steps:"
echo "1. Update REGISTRY in k8s/deployment.yaml to '${REGISTRY}'"
echo "2. Ensure your k3s cluster can pull from '${REGISTRY}'"
echo "3. Deploy: kubectl apply -f k8s/"
