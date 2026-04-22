#!/bin/bash

set -e

# Deploy script for k3s cluster
# Prerequisites:
#   1. kubectl configured to point to your k3s cluster
#   2. Image pushed to accessible registry
#   3. Update secrets in k8s/deployment.yaml before deploying

NAMESPACE="court-booker"
REGISTRY="${REGISTRY:-localhost:5000}"

echo "🚀 Deploying court-booker to k3s cluster..."
echo "Namespace: ${NAMESPACE}"
echo ""

# Check kubectl connection
if ! kubectl cluster-info &>/dev/null; then
    echo "❌ Cannot connect to k3s cluster"
    echo "Ensure kubectl is configured and cluster is running"
    exit 1
fi

# Apply manifests
echo "Applying Kubernetes manifests..."
kubectl apply -f k8s/

# Wait for deployment to be ready
echo ""
echo "Waiting for deployment to be ready..."
kubectl rollout status deployment/court-booker -n "${NAMESPACE}" --timeout=5m

# Show service info
echo ""
echo "✅ Deployment successful!"
echo ""
echo "Service information:"
kubectl get svc -n "${NAMESPACE}"
echo ""
echo "Pod status:"
kubectl get pods -n "${NAMESPACE}"
echo ""
echo "View logs:"
echo "  kubectl logs -f deployment/court-booker -n ${NAMESPACE}"
echo ""
echo "Port forwarding (to access on localhost:8080):"
echo "  kubectl port-forward -n ${NAMESPACE} svc/court-booker 8080:80"
