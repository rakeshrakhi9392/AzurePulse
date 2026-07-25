# Azure DevOps CI/CD — chrono-job-service

Pipeline file: [`azure-pipelines.yml`](azure-pipelines.yml)

Deploys **only** `chrono-job-service` (not gateway / scheduler / executor / auth-service). Infra (App Service, PostgreSQL Flexible Server, Key Vault, Application Insights) is expected from [`infra/azure/main.bicep`](infra/azure/main.bicep) — see [`infra/azure/deploy.md`](infra/azure/deploy.md). This pipeline builds, tests, pushes an image to ACR, and rolls that image onto the existing Web App.

No secrets belong in the YAML. ACR credentials and the Azure service connection **name** live in an Azure DevOps variable group (and/or pipeline variables).

---

## What the pipeline does

| Stage | Action |
|-------|--------|
| **Build** | `mvn -B -pl chrono-job-service -am verify` — builds bom/common/job-service and runs their tests. **Fails the pipeline if tests fail.** |
| **Container** | Builds [`chrono-job-service/Dockerfile`](chrono-job-service/Dockerfile) from the repo root and pushes to Azure Container Registry |
| **Deploy** | Points the Azure App Service (Linux container) at the new image tag (`Build.BuildId`) |

### Triggers

Runs on **push to `main`** when any of these paths change:

- `chrono-job-service/**`
- `chrono-bom/**`
- `chrono-common/**`
- `pom.xml`

Changes under scheduler / executor / gateway / auth-service alone **do not** start this pipeline. PR builds are disabled (`pr: none`).

---

## One-time Azure DevOps portal setup

### 1. Azure Container Registry

If you do not already have an ACR:

```bash
az acr create \
  --resource-group rg-chronoflow-demo \
  --name <uniqueAcrName> \
  --sku Basic \
  --admin-enabled true
```

Note:

- **Login server** — e.g. `uniqueacrname.azurecr.io` (`az acr show -n <uniqueAcrName> --query loginServer -o tsv`)
- **Admin username / password** — Portal → ACR → **Access keys**, or:

```bash
az acr credential show --name <uniqueAcrName>
```

Admin credentials are fine for a cheap demo. For longer-lived setups, prefer a service principal / managed identity with `AcrPush` / `AcrPull` and drop admin passwords from the variable group later.

### 2. ARM service connection (App Service deploy)

1. Azure DevOps → **Project settings** → **Service connections** → **New service connection**
2. Choose **Azure Resource Manager** → **Service principal (automatic)** (or manual if you manage the SP yourself)
3. Scope to the subscription (and optionally the demo resource group)
4. Name it something memorable, e.g. `chronoflow-azure-rm`
5. Enable **Grant access permission to all pipelines**, or authorize this pipeline on first run

The pipeline references this connection **by name** via the variable `azureServiceConnection` — not by a hardcoded value in YAML.

The identity behind the connection needs at least:

- **Website Contributor** (or Contributor) on the App Service / resource group — to update the container image
- If you later switch from ACR admin login to SP-based `az acr login`, also **AcrPush** on the registry

### 3. Link App Service ↔ ACR (pull at runtime)

App Service must be able to **pull** from ACR when it starts the container.

**Option A — ACR admin credentials on the Web App** (simplest for demos):

```bash
ACR_NAME=<uniqueAcrName>
ACR_USER=$(az acr credential show -n "$ACR_NAME" --query username -o tsv)
ACR_PASS=$(az acr credential show -n "$ACR_NAME" --query passwords[0].value -o tsv)
LOGIN_SERVER=$(az acr show -n "$ACR_NAME" --query loginServer -o tsv)

az webapp config container set \
  --resource-group rg-chronoflow-demo \
  --name <webAppName-from-bicep-output> \
  --docker-custom-image-name "$LOGIN_SERVER/chrono-job-service:latest" \
  --docker-registry-server-url "https://$LOGIN_SERVER" \
  --docker-registry-server-user "$ACR_USER" \
  --docker-registry-server-password "$ACR_PASS"
```

**Option B — managed identity + AcrPull** (better for ongoing use): enable the Web App system-assigned identity (already done by Bicep), grant it **AcrPull** on the registry, and configure the app to use managed identity for registry auth (`acrUseManagedIdentityCreds`).

After the first successful pipeline deploy, the **Deploy** stage updates the image tag; registry credentials above still need to be in place so the site can pull.

### 4. Variable group

1. Azure DevOps → **Pipelines** → **Library** → **+ Variable group**
2. Name it exactly: **`chronoflow-job-service`** (matches `azure-pipelines.yml`)
3. Add:

| Variable | Secret? | Example / notes |
|----------|---------|-----------------|
| `azureServiceConnection` | No | Exact name of the ARM service connection from step 2 (`chronoflow-azure-rm`) |
| `acrLoginServer` | No | `uniqueacrname.azurecr.io` |
| `acrUsername` | **Yes** | ACR admin username (or SP app id if you use that instead) |
| `acrPassword` | **Yes** | ACR admin password (or SP secret) |
| `webAppName` | No | Bicep output `webAppName` (e.g. `cfdemo-job-xxxxxx`) |
| `resourceGroupName` | No | e.g. `rg-chronoflow-demo` |

Optional overrides (defaults exist in YAML):

| Variable | Default in YAML | Purpose |
|----------|-----------------|---------|
| `imageRepository` | `chrono-job-service` | Repository name inside ACR |
| `imageTag` | `$(Build.BuildId)` | Override only if you need a custom tag scheme |

4. **Pipeline permissions**: open the variable group → **Pipeline permissions** → allow the chrono-job-service pipeline (or grant to all pipelines for a personal demo project).

### 5. Create the pipeline

1. **Pipelines** → **New pipeline** → select your repo
2. Choose **Existing Azure Pipelines YAML file**
3. Path: `/azure-pipelines.yml`
4. Save (do not need to run until variables + ACR + App Service exist)
5. On first run, approve any prompts to authorize the service connection and variable group

### 6. Order of operations checklist

1. Deploy Bicep (`infra/azure/deploy.md`) → note `webAppName`, `webAppUrl`
2. Create ACR; store login server + admin credentials
3. Configure App Service container registry credentials (step 3)
4. Create ARM service connection
5. Create variable group `chronoflow-job-service`
6. Create pipeline from `azure-pipelines.yml`
7. Push to `main` under a watched path (or **Run pipeline** manually)
8. Confirm image in ACR and site health: `https://<webAppHostname>/actuator/health`

---

## Local equivalents (optional)

```bash
# Same Maven scope as the Build stage
mvn -B -pl chrono-job-service -am verify

# Same image build as the Container stage (from repo root)
docker build -f chrono-job-service/Dockerfile -t chrono-job-service:local .
```

---

## Tear-down / cost

Deleting the demo resource group (`az group delete` in `infra/azure/deploy.md`) removes App Service + DB + Key Vault + Insights. **ACR** is often in that same RG — if so it is deleted too; remove ACR credentials from the variable group afterward. The Azure DevOps pipeline definition and variable group remain until you delete them in the project.
