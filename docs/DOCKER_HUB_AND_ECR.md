# Hosting Secman Docker Images: Docker Hub + AWS

Secman images are published to **Docker Hub** (distribution, outside AWS) and
**Amazon ECR** (what ECS/EKS actually pull). `docker/publish.sh` builds each image once and
pushes the same digest to both. The Dockerfiles already exist; this page covers registries only.

| Image | Dockerfile | Use |
|---|---|---|
| `secman-aio` | `docker/aws/Dockerfile` | One container: nginx + Astro SSR + Micronaut. Default for ECS/Fargate. |
| `secman-backend` | `docker/backend/Dockerfile` | Split deployment (compose split, EKS). Needs host-built JAR (the script builds it). |
| `secman-frontend` | `docker/frontend/Dockerfile` | Split deployment (nginx + SSR). |

Not published: `secman-db` (use the official `mariadb:11.4` or RDS) and the Go mobile relay
(`src/relay/deploy/Dockerfile`, separate lifecycle).

For the full ECS/RDS/ALB walkthrough see `DOCKER_AWS_DEPLOY_RUNBOOK.md`; for EKS see `docker/eks/`.

## 1. One-time setup

### Docker Hub
1. Create an organization/namespace and the repositories `secman-aio`, `secman-backend`,
   `secman-frontend`. **Make them private** unless you intend to publish the product.
   Private repos need a paid plan beyond the free single private repo.
2. Create an **access token** (Account settings → Personal access tokens, scope
   *Read & Write*; use a dedicated CI/service account, not a personal one). Store it in
   Proton Pass (`pass-cli`) like every other secret. Never put it in the repo or the image.

### AWS
- An IAM identity for publishing with `ecr:GetAuthorizationToken` and, on
  `arn:aws:ecr:<region>:<account>:repository/secman-*`: `CreateRepository`,
  `DescribeRepositories`, `BatchCheckLayerAvailability`, `InitiateLayerUpload`,
  `UploadLayerPart`, `CompleteLayerUpload`, `PutImage`.
- ECR repositories are created by the script (scan-on-push enabled). Recommended once:
  tag immutability and a lifecycle policy so old SHAs don't accumulate:
  ```bash
  aws ecr put-image-tag-mutability --repository-name secman-aio --image-tag-mutability IMMUTABLE_WITH_EXCLUSION \
    --image-tag-mutability-exclusion-filters filterType=WILDCARD,filter=latest
  aws ecr put-lifecycle-policy --repository-name secman-aio --lifecycle-policy-text \
    '{"rules":[{"rulePriority":1,"description":"keep last 30","selection":{"tagStatus":"any","countType":"imageCountMoreThan","countNumber":30},"action":{"type":"expire"}}]}'
  ```
  (If your CLI predates the exclusion flag, skip immutability or drop `latest` from your deploys.)

## 2. Build and publish

```bash
export DOCKERHUB_NAMESPACE=myorg
export DOCKERHUB_USERNAME=<ci-account>
export DOCKERHUB_TOKEN=<token from pass-cli>
export AWS_REGION=eu-central-1

./docker/publish.sh aio      # secman-aio only (default)
./docker/publish.sh split    # secman-backend + secman-frontend
./docker/publish.sh all
```

- Each image gets two tags per registry: the **git short SHA** (pin deployments to this) and
  `latest` (convenience only). Override with `IMAGE_TAG=v1.4.0`.
- Builds are `linux/amd64,linux/arm64` (Fargate x86 and Graviton, Apple Silicon). Narrow with
  `BUILD_PLATFORMS=linux/amd64` for speed. `aio` compiles Gradle inside Docker: give Docker ~4 GB RAM.
- `SKIP_HUB=1` or `SKIP_ECR=1` publishes to one registry only.
- The script runs `docker login` from `DOCKERHUB_TOKEN` via stdin; it is never echoed or written to
  the image. Secrets are runtime-only (`DB_PASSWORD`, `JWT_SECRET`, `SECMAN_ENCRYPTION_*`, see
  `docker/.env.example`): the backend refuses to boot on weak values by design.

## 3. Run on AWS

ECS/EKS should pull from **ECR**, same region, same account: no Docker Hub rate limit, IAM-based
auth, no outbound dependency on Hub at task start.

- ECS task definition: `"image": "<account>.dkr.ecr.<region>.amazonaws.com/secman-aio:<sha>"`; the task
  execution role needs `AmazonECSTaskExecutionRolePolicy` (covers ECR pull). Roll back by redeploying the previous SHA.
- EKS: set `image:` in `docker/eks/deployment-*.yaml` to the SHA tag (nodes need ECR read access).
- Everything else (RDS, Secrets Manager, ALB, health check `/health`) is in `DOCKER_AWS_DEPLOY_RUNBOOK.md`.

### Alternative: Docker Hub as the single source (ECR pull-through cache)
If you'd rather push only to Docker Hub (`SKIP_ECR=1`), let ECR cache it:
```bash
aws secretsmanager create-secret --name ecr-pullthroughcache/dockerhub \
  --secret-string '{"username":"<hub user>","accessToken":"<read-only token>"}'
aws ecr create-pull-through-cache-rule --ecr-repository-prefix dockerhub \
  --upstream-registry-url registry-1.docker.io \
  --credential-arn arn:aws:secretsmanager:<region>:<account>:secret:ecr-pullthroughcache/dockerhub-XXXX
# image: <account>.dkr.ecr.<region>.amazonaws.com/dockerhub/myorg/secman-aio:<sha>
```
Use a separate **read-only** token here. Trade-off: ECR only refreshes the cache on a pull, and a
Hub outage blocks the first pull of a new tag. Pushing to both registries avoids that.

## 4. Security notes

- Scan before promoting: ECR scan-on-push is on; for Hub use `docker scout cves` or Trivy in CI.
- Pin by SHA (or digest) in production; never deploy `latest`.
- Images contain no secrets. Check `docker history` if you add build args; never pass a secret as `--build-arg`.
- Rotate the Hub token on staff change; revoke it in Hub settings, then update `pass-cli`.
