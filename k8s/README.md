# Kubernetes Deployment (k3s on Raspberry Pi)

This guide covers deploying court-booker to a k3s cluster running on Raspberry Pis.

## Prerequisites

- **k3s cluster** running on Raspberry Pi(s) (arm64 or arm/v7)
- **kubectl** configured to access your cluster
- **Docker** with buildx support (for building multi-arch images)
- A **private Docker registry** (e.g., Docker Registry, Harbor) accessible from the cluster

## Quick Start

### 1. Build and Push Docker Image

```bash
# Set your registry
export REGISTRY="my-registry.local:5000"

# Build for all architectures and push to registry
./scripts/build.sh v1.0.0

# Or build locally (current architecture only, faster)
./scripts/build-local.sh v1.0.0
```

### 2. Create the Credentials Secret (out of band)

The tracked manifests intentionally contain no Secret resource. Create the
`court-booker-credentials` secret directly in the cluster **before** applying the
Deployment, substituting your real values for the placeholders. Never write real
credentials into any file in this repository.

```bash
kubectl create namespace court-booker
kubectl create secret generic court-booker-credentials \
  --from-literal=login.user.name="REPLACE_WITH_EMAIL" \
  --from-literal=login.user.password="REPLACE_WITH_PASSWORD" \
  --from-literal=notifications.webhook.url="REPLACE_WITH_WEBHOOK_OR_EMPTY" \
  -n court-booker
```

### 3. Update Image Registry

In `k8s/deployment.yaml`, update:

```yaml
image: my-registry.local:5000/court-booker:latest
```

### 4. Deploy

```bash
# Apply all manifests
kubectl apply -f k8s/

# Or use the deployment script
./scripts/deploy.sh
```

### 5. Verify Deployment

```bash
# Check deployment status
kubectl get deployment -n court-booker

# View pod logs
kubectl logs -f deployment/court-booker -n court-booker

# Port forward to test locally
kubectl port-forward -n court-booker svc/court-booker 8080:80

# Access the app
curl http://localhost:8080/actuator/health
```

## Architecture

The deployment includes:

- **Namespace**: Isolated `court-booker` namespace
- **Secret**: `court-booker-credentials`, created out of band (see step 2) — not tracked in this repository
- **ConfigMap**: Application configuration
- **PersistentVolumeClaim**: Stores schedules.json (100Mi, local-path storage)
- **Deployment**: Single pod with:
  - Health checks (liveness + readiness)
  - Resource limits optimized for Raspberry Pi
  - Security context (non-root user)
  - Node affinity (prefers arm64/arm nodes)
- **Service**: ClusterIP service exposing port 8080
- **Ingress**: Traefik ingress (default k3s ingress controller)

## Customization

### Resource Limits

For different Raspberry Pi models:

```yaml
# Raspberry Pi 3B+ (512MB RAM) - conservative
resources:
  requests:
    memory: "64Mi"
    cpu: "25m"
  limits:
    memory: "256Mi"
    cpu: "250m"

# Raspberry Pi 4 (2GB+ RAM) - comfortable
resources:
  requests:
    memory: "128Mi"
    cpu: "50m"
  limits:
    memory: "512Mi"
    cpu: "500m"

# Raspberry Pi 5 (8GB RAM) - generous
resources:
  requests:
    memory: "256Mi"
    cpu: "100m"
  limits:
    memory: "1Gi"
    cpu: "1000m"
```

### Ingress Hostname

Update the ingress rule to match your setup:

```yaml
rules:
  - host: court-booker.local  # or your domain
    http:
      paths:
        - path: /
          pathType: Prefix
```

Then add to your `/etc/hosts` or configure your DNS:

```bash
echo "192.168.x.x court-booker.local" >> /etc/hosts
```

### Private Docker Registry

If using a private registry, create an image pull secret:

```bash
kubectl create secret docker-registry regcred \
  --docker-server=my-registry.local:5000 \
  --docker-username=username \
  --docker-password=password \
  -n court-booker

# Then update the Deployment to reference it:
# spec.template.spec.imagePullSecrets:
#   - name: regcred
```

## Scaling

**Do not scale this application beyond one replica.** The Better account login,
session token, and shopping cart are shared external resources: two pods would race
each other for the same cart and could produce duplicate or conflicting bookings.
The Deployment uses `strategy: Recreate` for the same reason — a rolling update
would briefly run two pods at once. Keep `replicas: 1`, and do not deploy during
the booking window.

## Monitoring

### Health Checks

The deployment includes:

- **Liveness Probe**: Restarts pod if unhealthy
- **Readiness Probe**: Removes from service if not ready

### Logs

```bash
# View current logs
kubectl logs deployment/court-booker -n court-booker

# Follow logs
kubectl logs -f deployment/court-booker -n court-booker

# View previous crash logs
kubectl logs --previous deployment/court-booker -n court-booker
```

### Events

```bash
# Watch deployment events
kubectl describe deployment court-booker -n court-booker

# Watch all events in namespace
kubectl get events -n court-booker
```

## Cleanup

```bash
# Delete entire deployment and namespace
./scripts/clean.sh

# Or manually:
kubectl delete namespace court-booker
```

## Troubleshooting

### Pod won't start

```bash
# Check pod events
kubectl describe pod <pod-name> -n court-booker

# Check logs
kubectl logs <pod-name> -n court-booker

# Check resource availability
kubectl top nodes
kubectl top pods -n court-booker
```

### Image pull issues

```bash
# Verify image exists in registry
docker pull my-registry.local:5000/court-booker:latest

# Check ImagePullBackOff
kubectl describe pod <pod-name> -n court-booker

# Ensure image pull secret is configured (if using private registry)
kubectl get secrets -n court-booker
```

### Health probe failures

```bash
# Test health endpoint locally
kubectl exec <pod-name> -n court-booker -- curl localhost:8080/actuator/health

# Check probe configuration
kubectl get deployment court-booker -n court-booker -o yaml | grep -A 10 "Probe"
```

## Building Multi-Architecture Images

The Docker buildx build process creates images for:

- `linux/amd64` - Regular PC/Mac
- `linux/arm64` - Raspberry Pi 4/5 (64-bit)

### Setup buildx (first time only)

```bash
# Install binfmt support for cross-compilation
docker run --privileged --rm tonistiigi/binfmt --install all

# Create/use builder instance
docker buildx create --use
```

### Manual multi-arch build

```bash
docker buildx build \
  --platform linux/amd64,linux/arm64 \
  --tag my-registry.local:5000/court-booker:v1.0.0 \
  --push \
  .
```

