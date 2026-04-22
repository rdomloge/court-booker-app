#!/bin/bash

set -e

# Local build for current architecture (faster, no push)
# Useful for quick testing before multi-arch builds

REGISTRY="${REGISTRY:-localhost:5000}"
IMAGE_NAME="court-booker"
VERSION="${1:-latest}"
FULL_IMAGE="${REGISTRY}/${IMAGE_NAME}:${VERSION}"

echo "🐳 Building Docker image for local architecture..."
echo "Image: ${FULL_IMAGE}"
echo ""

docker build -t "${FULL_IMAGE}" .

echo ""
echo "✅ Build complete!"
echo "Test locally with: docker run -p 8080:8080 ${FULL_IMAGE}"
