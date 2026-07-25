# Deploy / tear down AzurePulse Azure demo stack

Bicep template: [`main.bicep`](main.bicep)

**What it provisions (PLAN.md):**

| Resource | Notes |
|----------|--------|
| Linux App Service (container) + plan | Default SKU **B1** (Basic). **F1 Free does not support custom containers** — only use `appServiceSkuName=F1` if you switch off containers later. |
| Azure Database for PostgreSQL Flexible Server | Burstable **Standard_B1ms**, Postgres 16, DB `chronoflow` |
| Application Insights (+ Log Analytics) | Workspace-based |
| Key Vault | RBAC; secrets for DB password + Insights connection string |
| Role assignment | App Service **system-assigned MI** → **Key Vault Secrets User** |

Secrets are **not** stored as plain App Settings. App Service uses Key Vault references (`@Microsoft.KeyVault(...)`) so the platform resolves them via the managed identity.

This doc only lists commands — run them yourself against your subscription. Nothing here is executed by CI unless you wire it later.

---

## Prerequisites

- Azure CLI logged in: `az login`
- Subscription selected: `az account set --subscription "<subscription-id-or-name>"`
- A container image for `chrono-job-service` reachable by App Service (pass `containerImage=...`), or deploy the template first and update the image later in the portal / with `az webapp config container set`

---

## 1. Create a resource group (cheap tear-down unit)

Pick a region close to you. Example uses `eastus`.

```bash
az group create \
  --name rg-chronoflow-demo \
  --location eastus
```

---

## 2. Deploy the Bicep template

From the **repository root** (or adjust the `--template-file` path).

Replace the password with a strong value (do not commit it). Optionally override names / SKUs / image.

```bash
az deployment group create \
  --resource-group rg-chronoflow-demo \
  --template-file infra/azure/main.bicep \
  --parameters \
    namePrefix=cfdemo \
    location=eastus \
    appServiceSkuName=B1 \
    postgresSkuName=Standard_B1ms \
    postgresAdminUsername=chronoadmin \
    postgresAdminPassword='REPLACE_WITH_STRONG_PASSWORD' \
    postgresDatabaseName=chronoflow \
    containerImage='chronoflow/chrono-job-service:latest'
```

### Useful optional parameters

| Parameter | Default | Purpose |
|-----------|---------|---------|
| `namePrefix` | `cfdemo` | Prefix for resource names (keep ≤12 chars; Key Vault name ≤24) |
| `uniqueSuffix` | hash of RG id | Change if you need a fresh name set without deleting soft-deleted Key Vaults |
| `appServiceSkuName` | `B1` | `B1` / `B2` (or `F1` — not for containers) |
| `postgresSkuName` | `Standard_B1ms` | Cheapest Flexible Server compute |
| `postgresVersion` | `16` | Matches local Compose |
| `containerImage` | `chronoflow/chrono-job-service:latest` | Your real image registry/tag |
| `containerPort` | `8081` | Matches the job-service Dockerfile |

### PowerShell (same deployment)

```powershell
az deployment group create `
  --resource-group rg-chronoflow-demo `
  --template-file infra/azure/main.bicep `
  --parameters `
    namePrefix=cfdemo `
    location=eastus `
    appServiceSkuName=B1 `
    postgresSkuName=Standard_B1ms `
    postgresAdminUsername=chronoadmin `
    postgresAdminPassword='REPLACE_WITH_STRONG_PASSWORD' `
    postgresDatabaseName=chronoflow `
    containerImage='chronoflow/chrono-job-service:latest'
```

### Inspect outputs after deploy

```bash
az deployment group show \
  --resource-group rg-chronoflow-demo \
  --name main \
  --query properties.outputs \
  --output json
```

If Azure named the deployment differently, list deployments first:

```bash
az deployment group list --resource-group rg-chronoflow-demo --query "[].name" -o tsv
```

Notable outputs: `webAppUrl`, `postgresFqdn`, `keyVaultUri`, `webAppPrincipalId`.

---

## 3. Smoke-check (optional)

```bash
# Resolve hostname from outputs, then:
curl -sS "https://<webAppHostname>/actuator/health"
```

Expect healthy only after a valid container image is running and Postgres + Key Vault references resolve.

---

## 4. Tear down (stop all spend)

Delete the **entire resource group** — App Service, Flexible Server, Insights, Log Analytics, Key Vault, role assignments:

```bash
az group delete \
  --name rg-chronoflow-demo \
  --yes \
  --no-wait
```

- `--yes` skips confirmation.
- `--no-wait` returns immediately; Azure continues deleting in the background.

Check until gone:

```bash
az group exists --name rg-chronoflow-demo
# → false when fully deleted
```

### Key Vault soft-delete (reusing the same vault name)

Key Vaults are soft-deleted for 7 days (template sets purge protection **off**). If a later deploy fails because the vault name is still reserved:

```bash
# List soft-deleted vaults
az keyvault list-deleted --query "[?contains(name, 'cfdemo')].{name:name, location:properties.location}" -o table

# Permanently remove so the name can be reused
az keyvault purge --name <vault-name> --location eastus
```

PostgreSQL Flexible Server names can also take a short time to free after RG delete; wait a few minutes or change `namePrefix` / `uniqueSuffix` if create fails on name conflict.

---

## Cost control tips between demos

1. Prefer **one RG per demo session** and always `az group delete` when finished.
2. Keep SKUs at defaults: **B1** + **Standard_B1ms** + 32 GB storage.
3. Do not enable purge protection, geo-redundant backup, or HA (template already leaves them off).
4. Tear down overnight; do not leave Flexible Server running idle between sessions.
