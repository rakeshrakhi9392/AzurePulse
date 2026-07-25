# Azure setup — chrono-job-service (`azure` profile)

This document covers the **Azure Database for PostgreSQL – Flexible Server** path chosen in `PLAN.md`, Azure Key Vault secrets, and **Application Insights** telemetry for the `azure` Spring profile.

Local / Docker Compose is unchanged: run without `SPRING_PROFILES_ACTIVE=azure` and keep using `infra/docker/docker-compose.yml` with the default `application.yml` (Micrometer → OTLP → OTel Collector → Jaeger / Prometheus / Grafana).

---

## Activate the profile

```bash
export SPRING_PROFILES_ACTIVE=azure
# or App Service Application Setting: SPRING_PROFILES_ACTIVE=azure
```

Config file: `chrono-job-service/src/main/resources/application-azure.yml`  
Flyway migrations: same as local — `classpath:db/migration` (`V1__init_chronoflow_schema.sql`). No MSSQL port; schema stays Postgres.

---

## Environment variables (non-secrets / endpoints)

Set these as App Service settings (or local env when testing the profile). **Do not** commit real values.

| Variable | Required | Purpose |
|----------|----------|---------|
| `SPRING_PROFILES_ACTIVE` | yes | Must include `azure` |
| `AZURE_KEYVAULT_ENDPOINT` | yes | Key Vault URI, e.g. `https://<vault-name>.vault.azure.net/` |
| `AZURE_POSTGRES_HOST` | yes | Flexible Server FQDN, e.g. `chronoflow-pg.postgres.database.azure.com` |
| `AZURE_POSTGRES_PORT` | no | Default `5432` |
| `AZURE_POSTGRES_DATABASE` | yes | Database name (e.g. `chronoflow`) |
| `AZURE_POSTGRES_USERNAME` | yes | DB user (Flexible Server often `user@servername` style depending on auth mode) |
| `AZURE_KAFKA_BOOTSTRAP_SERVERS` | no | Optional; job-created publish only. Empty is OK for CRUD smoke tests |
| `SERVER_PORT` | no | Default `8081` |
| `AZURE_POSTGRES_PASSWORD` | no | **Fallback only** if Key Vault secret is missing (prefer Key Vault; avoid in production) |

JDBC URL built by the profile:

```text
jdbc:postgresql://${AZURE_POSTGRES_HOST}:${AZURE_POSTGRES_PORT}/${AZURE_POSTGRES_DATABASE}?sslmode=require
```

Hibernate: `ddl-auto: validate` (same convention as other AzurePulse services).

---

## Azure Key Vault — required secret names

Spring Cloud Azure (`spring-cloud-azure-starter-keyvault-secrets`) loads Key Vault secrets into the Spring `Environment`. Hyphens in secret names map to dots in property names.

| Key Vault secret name | Spring property | Required | Used for |
|-----------------------|-----------------|----------|----------|
| `spring-datasource-password` | `spring.datasource.password` | **Yes** | PostgreSQL password for the datasource |
| `applicationinsights-connection-string` | `applicationinsights.connection.string` | **Yes** (azure + Insights) | Application Insights connection string for Azure Monitor OTel Distro |
| `azure-openai-endpoint` | `azure.openai.endpoint` | **Yes** (for `/jobs/natural`) | Azure OpenAI resource endpoint, e.g. `https://<resource>.openai.azure.com/` |
| `azure-openai-api-key` | `azure.openai.api-key` | **Yes** (for `/jobs/natural`) | Azure OpenAI API key |
| `azure-openai-deployment-name` | `azure.openai.deployment-name` | **Yes** (for `/jobs/natural`) | Chat model deployment name (e.g. `gpt-4o-mini`) |
| `spring-datasource-username` | `spring.datasource.username` | No | Optional; if present, overrides `AZURE_POSTGRES_USERNAME` |

### Create secrets (examples)

```bash
az keyvault secret set \
  --vault-name <vault-name> \
  --name spring-datasource-password \
  --value '<flexible-server-password>'

az keyvault secret set \
  --vault-name <vault-name> \
  --name applicationinsights-connection-string \
  --value 'InstrumentationKey=...;IngestionEndpoint=https://....in.applicationinsights.azure.com/'

az keyvault secret set \
  --vault-name <vault-name> \
  --name azure-openai-endpoint \
  --value 'https://<resource>.openai.azure.com/'

az keyvault secret set \
  --vault-name <vault-name> \
  --name azure-openai-api-key \
  --value '<azure-openai-key>'

az keyvault secret set \
  --vault-name <vault-name> \
  --name azure-openai-deployment-name \
  --value 'gpt-4o-mini'
```

Optional username in vault:

```bash
az keyvault secret set \
  --vault-name <vault-name> \
  --name spring-datasource-username \
  --value '<db-username>'
```

### Authentication to Key Vault

The app uses **DefaultAzureCredential** (via Spring Cloud Azure). Typical production setup:

1. Enable a **system-assigned** or **user-assigned managed identity** on the App Service.
2. Grant that identity Key Vault RBAC role **Key Vault Secrets User** (or access policy Get/List on secrets).
3. Set `AZURE_KEYVAULT_ENDPOINT` to the vault URI.

Local debugging of the `azure` profile can use `az login` so DefaultAzureCredential picks up the CLI session.

---

## Natural-language job create (Azure OpenAI)

**Endpoint (azure profile only):** `POST /api/v1/jobs/natural`

Uses **Azure OpenAI** to turn a plain-English schedule into a UNIX cron expression, validates it with the same cron-utils check as `JobService.createJob`, then creates the job through that existing path (no duplicated persistence logic).

Requires the three `azure-openai-*` Key Vault secrets above. Invalid model output → **400** (job is not created).

### Example 1 — daily at 9am (success)

Request:

```http
POST /api/v1/jobs/natural
Content-Type: application/json

{
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "description": "run every day at 9am",
  "targetUrl": "https://example.com/hooks/daily-report"
}
```

Response `201 Created` (cron derived by the model; exact expression may vary slightly but must pass UNIX validation):

```json
{
  "id": 42,
  "name": "run every day at 9am",
  "cronExpression": "0 9 * * *",
  "targetUrl": "https://example.com/hooks/daily-report",
  "status": "ACTIVE",
  "createdAt": "2026-07-25T12:00:00Z"
}
```

### Example 2 — weekly (success)

Request:

```http
POST /api/v1/jobs/natural
Content-Type: application/json

{
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "description": "every Monday at noon",
  "targetUrl": "https://example.com/hooks/weekly-digest"
}
```

Response `201 Created`:

```json
{
  "id": 43,
  "name": "every Monday at noon",
  "cronExpression": "0 12 * * 1",
  "targetUrl": "https://example.com/hooks/weekly-digest",
  "status": "ACTIVE",
  "createdAt": "2026-07-25T12:05:00Z"
}
```

### Example 3 — model returns invalid cron (400)

If Azure OpenAI returns something that fails cron-utils UNIX validation, the API rejects it and does **not** persist a job:

```http
POST /api/v1/jobs/natural
Content-Type: application/json

{
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "description": "asdf not a schedule",
  "targetUrl": "https://example.com/hooks/x"
}
```

Response `400 Bad Request`:

```json
{
  "status": "BAD_REQUEST",
  "message": "Azure OpenAI returned an invalid UNIX cron expression: 'not-a-cron'. Refine the description (e.g. 'every day at 9am') and try again.",
  "timestamp": "2026-07-25T12:10:00Z"
}
```

---

## Application Insights / Azure Monitor (azure profile)

Under `azure`, job-service uses **`com.azure:azure-monitor-opentelemetry-autoconfigure`** (Azure Monitor OpenTelemetry Distro) so **traces, metrics, and logs** export to Application Insights.

- Connection string: Key Vault only (`applicationinsights-connection-string`) — never hardcoded in YAML/source.
- Local default profile: **unchanged** — still `management.otlp.tracing.endpoint` → Compose OTel Collector → Jaeger.
- On `azure`, OTLP-to-localhost autoconfig is excluded so the app does not try to reach Compose from App Service.

### Custom reliability spans

| Span name | Where | When | Attributes / signal |
|-----------|--------|------|---------------------|
| `chronoflow.job.create` | `chrono-job-service` `JobService` | Job created successfully (or error recorded on failure) | `chronoflow.event=JOB_CREATED`, tenant/job ids, cron |
| `chronoflow.gateway.api_key_validation_failed` | `chrono-api-gateway` `ApiKeyAuthFilter` | Missing/invalid API key → 401 | `chronoflow.event=API_KEY_VALIDATION_FAILED`, reason, route |
| `chronoflow.gateway.rate_limit_rejected` | `chrono-api-gateway` `RedisRateLimitFilter` | Tenant over limit → 429 | `chronoflow.event=RATE_LIMIT_REJECTED`, tenant, limit, count |

Matching domain logs: `JOB_CREATED`, `API_KEY_VALIDATION_FAILED`, `RATE_LIMIT_REJECTED`.

**Where they show up:**

| Runtime | Job create span | Auth failure / rate-limit spans |
|---------|-----------------|----------------------------------|
| Local (default profile + Compose) | Jaeger (via OTLP) | Jaeger (gateway OTLP) |
| Azure (`azure` profile job-service) | **Application Insights** | Local Jaeger today (gateway not on azure profile yet); same span names ready when gateway is Azure-enabled |

### Where to look in the Azure Portal

Open your **Application Insights** resource linked to the connection string in Key Vault:

1. **Live Metrics**  
   - Portal → Application Insights → **Live Metrics**  
   - Confirms the App Service is attached and streaming (request rate, failures, overall health) while you hit job APIs.

2. **Transaction search**  
   - Portal → Application Insights → **Transaction search** (or **Investigate → Transaction search**)  
   - Filter by name / operation: `chronoflow.job.create`  
   - Open a result to see the end-to-end transaction, custom attributes (`chronoflow.tenant.id`, `chronoflow.job.id`, etc.), and related dependencies (e.g. PostgreSQL).

3. **Failures**  
   - Portal → Application Insights → **Failures**  
   - Surfaces failed requests and exceptions (e.g. job create with invalid cron / missing tenant).  
   - Failed custom spans set OTel `ERROR` status and record the exception — they appear here and in Transaction search as failed operations.

Optional KQL (Logs blade) starters:

```kusto
// Custom job-create spans
dependencies
| where name == "chronoflow.job.create" or name contains "chronoflow.job"
| order by timestamp desc
| take 50

// Or requests / traces depending on ingestion mapping
union requests, dependencies, traces
| where operation_Name contains "chronoflow" or name contains "chronoflow" or message contains "JOB_CREATED"
| order by timestamp desc
| take 50
```

---

## What stays local-only

| Asset | Azure profile behavior |
|-------|------------------------|
| `application.yml` | Untouched; still used for default/local |
| `infra/docker/docker-compose.yml` | Untouched (Jaeger/Grafana/Prometheus/OTel Collector) |
| Redis | Auto-config **excluded** under `azure` (job-service does not need it for REST) |
| Kafka | Optional via `AZURE_KAFKA_BOOTSTRAP_SERVERS`; full disable flag is a later step per `PLAN.md` |
| Flyway SQL | Same Postgres `V1__init_chronoflow_schema.sql` — **no** Azure SQL / T-SQL variant |
| OTLP → Jaeger | Used on **default** profile only; azure uses Application Insights instead |

---

## Verify locally (compile / default profile)

```bash
# Default profile artifacts unchanged — compile job-service (+ gateway if you pulled span changes)
mvn -pl chrono-job-service,chrono-api-gateway -am clean compile

# Local run still uses application.yml + Compose (do NOT set azure profile)
docker compose -f infra/docker/docker-compose.yml up -d
mvn -pl chrono-job-service spring-boot:run
```

After creating a job locally, search Jaeger for span `chronoflow.job.create`. After a bad API key via the gateway, search for `chronoflow.gateway.api_key_validation_failed`.

---

## Dependency notes

| Concern | Artifact |
|---------|----------|
| Key Vault | `com.azure.spring:spring-cloud-azure-starter-keyvault-secrets` (+ Spring Cloud Azure BOM 5.x) |
| Application Insights | `com.azure:azure-monitor-opentelemetry-autoconfigure` (Azure Monitor OTel Distro) |
| Azure OpenAI (natural cron) | `com.azure:azure-ai-openai` |
| Local tracing (unchanged) | `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp` |
