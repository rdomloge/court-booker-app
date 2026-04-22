#!/bin/bash

set -e

# Clean up k3s deployment

NAMESPACE="court-booker"

echo "🧹 Removing court-booker from k3s cluster..."
echo "Namespace: ${NAMESPACE}"
echo ""

read -p "Are you sure? (y/N) " -n 1 -r
echo
if [[ ! $REPLY =~ ^[Yy]$ ]]; then
    echo "Aborted."
    exit 1
fi

kubectl delete namespace "${NAMESPACE}" || echo "Namespace already deleted"

echo "✅ Cleanup complete!"
