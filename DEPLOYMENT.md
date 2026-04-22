# Deployment Guide

This document covers deploying court-booker to a Kubernetes cluster (k3s on Raspberry Pi).

## Overview

- **Dockerfile**: Multi-stage build optimized for ARM architectures
- **scripts/build.sh**: Build and push images to Docker registry (multi-arch)
- **scripts/build-local.sh**: Quick local build for testing
- **scripts/deploy.sh**: Deploy to k3s cluster
- **scripts/clean.sh**: Clean up deployment
- **k8s/deployment.yaml**: Kubernetes manifests (Namespace, Secret, ConfigMap, Deployment, Service, Ingress)

## 5-Minute Setup

### 1. Prepare Registry

Ensure you have a Docker registry accessible to your k3s cluster:

```bash
# Option A: Using local registry on k3s cluster
# See: https://docs.k3s.io/installation/private-registry

# Option B: Use Docker Hub or other hosted registry
export REGISTRY=docker.io/yourusername
```

### 2. Build and Push Image

```bash
# Install buildx (first time only)
docker run --privileged --rm tonistiigi/binfmt --install all

# Build for all architectures
./scripts/build.sh latest
```

### 3. Configure Secrets

```bash
# Option A: Update k8s/deployment.yaml manually
# Edit the Secret section and replace CHANGEME values

# Option B: Use kubectl to create secret
kubectl create namespace court-booker
kubectl create secret generic court-booker-credentials \
  --from-literal=login.user.name="your-email@example.com" \
  --from-literal=login.user.password="your-password" \
  --from-literal=notifications.webhook.url="" \
  -n court-booker
```

### 4. Update Image Reference

In `k8s/deployment.yaml`, update:

```yaml
containers:
  - name: court-booker
    image: YOUR_REGISTRY/court-booker:latest
```

### 5. Deploy

```bash
./scripts/deploy.sh
```

## Detailed Documentation

See `k8s/README.md` for:

- Architecture overview
- Customization options
- Scaling and monitoring
- Troubleshooting
- Advanced configuration

## Quick Commands

```bash
# View deployment status
kubectl get deployment -n court-booker

# View pod logs (live)
kubectl logs -f deployment/court-booker -n court-booker

# Access app locally
kubectl port-forward -n court-booker svc/court-booker 8080:80
curl http://localhost:8080/actuator/health

# Check resource usage
kubectl top pods -n court-booker

# Delete everything
./scripts/clean.sh
```

## Next Steps

- [ ] Set up Docker registry (if not already done)
- [ ] Configure credentials in k8s/deployment.yaml
- [ ] Update REGISTRY variable in build scripts
- [ ] Run `./scripts/build.sh latest`
- [ ] Update image reference in k8s/deployment.yaml
- [ ] Run `./scripts/deploy.sh`
- [ ] Verify with `kubectl logs -f deployment/court-booker -n court-booker`

