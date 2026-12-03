# Quick Start

This guide helps you get Kairos running quickly for local testing or small deployments.

## Choose Your Path

- Run from source with Maven Wrapper (best for development)
- Run with Docker image (fastest runtime setup)
- Run with Helm chart on Kubernetes (cluster deployments)

---

## Prerequisites

- Java 25+ (for source run)
- Docker (for container run)
- Kubernetes 1.20+ and Helm 3+ (for chart install)

---

## Option 1: Run from Source

```bash
git clone https://github.com/wenisch-tech/Kairos.git
cd Kairos
./mvnw spring-boot:run
```

Open:

```text
http://localhost:8080
```

Default credentials on first startup:

| Email | Password |
|-------|----------|
| `admin@kairos.local` | `admin` |

Change the default password immediately after first login in **Admin → Users → Change password**. Local passwords must contain at least eight characters; OIDC passwords are managed by the identity provider.

See the [User Management guide](user-management.md) for creating local accounts, assigning roles, changing passwords, and handling OIDC users.

---

## Option 2: Run with Docker

```bash
docker run -d \
  --name kairos \
  -p 8080:8080 \
  -v kairos-data:/app/data \
  ghcr.io/wenisch-tech/kairos:latest
```

Open `http://localhost:8080` and log in with the same default admin credentials shown above.

---

## Option 3: Run with Helm (Kubernetes)

Add chart repo and install:

```bash
helm repo add wenisch-tech https://charts.wenisch.tech
helm repo update
helm install kairos wenisch-tech/kairos -n kairos --create-namespace
```

Check release status:

```bash
helm status kairos -n kairos
```

For local cluster access, use port-forward:

```bash
kubectl port-forward -n kairos svc/kairos 8080:8080
```

Then open `http://localhost:8080`.

---

## Image Metadata and Verification

The images carry [OCI labels and annotations](https://github.com/opencontainers/image-spec/blob/main/annotations.md): title, description, version, source commit, licence, documentation and the base image they were built on. Read the labels with:

```bash
docker pull ghcr.io/wenisch-tech/kairos:latest
docker image inspect ghcr.io/wenisch-tech/kairos:latest --format '{{json .Config.Labels}}'
```

Labels are only claims: anyone can build an image with the same ones. To confirm that an image was built by this project, verify its signature and attestations. The experimental `native-distroless-*` images carry labels but are not signed or attested.

**Signature** ([cosign](https://docs.sigstore.dev/cosign/system_config/installation/) 3 or newer), signed without a long-lived key by the release workflow on `main`:

```bash
cosign verify ghcr.io/wenisch-tech/kairos:latest \
  --certificate-identity=https://github.com/wenisch-tech/Kairos/.github/workflows/_docker.yml@refs/heads/main \
  --certificate-oidc-issuer=https://token.actions.githubusercontent.com
```

**Build provenance** ([GitHub CLI](https://cli.github.com/)), which shows the repository, commit and workflow that produced the image:

```bash
gh attestation verify oci://ghcr.io/wenisch-tech/kairos:latest --repo wenisch-tech/Kairos
```

**SBOM** (SPDX 2.3): the operating system and Java packages in the `linux/amd64` image, signed like the provenance. This verifies it and saves it as a file:

```bash
gh attestation verify oci://ghcr.io/wenisch-tech/kairos:latest --repo wenisch-tech/Kairos \
  --predicate-type https://spdx.dev/Document/v2.3 \
  --format json --jq '.[0].verificationResult.statement.predicate' > sbom.spdx.json
```

Images released before this was introduced have no SBOM attestation, and their provenance is held by GitHub only, not in the registry.

In deployments, verify and then use the digest (`ghcr.io/wenisch-tech/kairos@sha256:...`) printed by these commands, because a tag can move.

### Copying to Harbor or Artifactory

The signature, provenance and SBOM are stored next to the image as OCI referrers. Harbor shows signatures in this format from version 2.15 and Artifactory from 7.133. A plain `docker pull` and `docker push` leaves them behind, and some replication setups do too. Copy the image together with them using [ORAS](https://oras.land/) instead:

```bash
oras cp -r ghcr.io/wenisch-tech/kairos:latest registry.example.com/tools/kairos:latest
```

To check the provenance of the copy against what was copied with it, add `--bundle-from-oci`:

```bash
gh attestation verify oci://registry.example.com/tools/kairos:latest --repo wenisch-tech/Kairos --bundle-from-oci
```

---

## First Steps After Login

1. Change the default admin password.
2. Add your first resource in **Admin -> Manage Resources**.
3. Create or edit a resource group and set its visibility (`PUBLIC`, `AUTHENTICATED`, `HIDDEN`) as needed. A resource can belong to **multiple groups** — hold Ctrl/⌘ in the group selector to assign more than one.
4. Trigger a manual check on the resource detail page.
5. Optionally create a least-privilege API key in **Admin -> API Keys** for automation. See [API keys and permissions](api-keys.md).

---

## Common Next Tasks

- Runtime and database tuning: [configuration.md](configuration.md)
- Instant check configuration and behavior: [instant-check.md](instant-check.md)
- Resource auth patterns: [authentication.md](authentication.md)
- API usage and payloads: [api.md](api.md)
- API key permissions and rotation: [api-keys.md](api-keys.md)
- Import/export resources: [importexport.md](importexport.md)
- Docker registry pullability behavior: [docker-pullability.md](docker-pullability.md)
- Common failures and fixes: [troubleshooting.md](troubleshooting.md)
