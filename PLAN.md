# Azure Extension Plan

**Status:** planning only — no implementation until explicit go-ahead.  
**Constraint:** existing local / Docker Compose path must keep working unchanged (default profile + `infra/docker/docker-compose.yml`).

**Inputs reviewed for this plan:**

- `pom.xml` — Maven multi-module parent (`chrono-job-service` among five runnable services)
- `chrono-job-service/src/main/resources/application.yml` — Postgres + Kafka + Redis + OTLP defaults (localhost)
- `chrono-job-service/.../db/migration/V1__init_chronoflow_schema.sql` — Postgres DDL (`UUID`, `BIGSERIAL`, `TIMESTAMP WITH TIME ZONE`)
- `infra/docker/docker-compose.yml` — local Postgres 16, Redis, Kafka/ZK, OTel/Jaeger/Grafana/Prometheus

---

## 1. Deploy target: is `chrono-job-service` the right module?

**Recommendation: yes — agree.** It is the right first Azure surface.

### Why it fits

| Criterion | Evidence |
|-----------|----------|
| Owns tenants + jobs | `TenantController`, `TenantService`, `JobController`, `JobService` |
| Public REST surface | `POST /api/v1/tenants`, `POST /api/v1/tenants/{id}/api-keys`, `POST/GET /api/v1/jobs`, health |
| Simplest standalone slice | Does not need scheduler, executor, or gateway to demonstrate CRUD + Flyway + Azure hosting |
| Schema ownership | Flyway `V1__init_chronoflow_schema.sql` + `flyway_schema_history_job` |

Gateway (`chrono-api-gateway`) would pull in Spring Cloud Gateway, Redis rate limiting, and a live auth-service dependency — heavier for a first Azure cut. Scheduler/executor require Redis schedule index + Kafka consume + webhook outbound — not needed to prove Azure App Service + DB + Insights + AD.

### Caveats (not disagreements — implementation constraints)

`chrono-job-service` is **not dependency-free** today:

1. **Kafka is on the create-job path.** `JobService.createJob` always calls `kafkaTemplate.send(...)` for `chronoflow.job.created.v1`. Local Compose provides Kafka; Azure App Service alone does not. The `azure` profile must either:
   - make publish **best-effort / optional** (log + continue when broker unreachable), or
   - point at **Azure Event Hubs for Kafka**, or
   - introduce a small **feature flag** (`app.kafka.enabled=false` under `azure`) so job CRUD works without a broker.
2. **Redis is configured** in `application.yml` (`spring.data.redis`). Job-service code paths reviewed for this plan do not appear to *require* Redis for tenant/job REST (Redis is primarily gateway rate-limit + scheduler). Azure profile should not fail startup if Redis is absent (disable auto-config or omit Redis host under `azure`).
3. **API-key validation at the edge** still lives in gateway + auth-service. Azure-deployed job-service alone exposes create-tenant / create-key / jobs **without** gateway auth unless Azure AD (and/or a later gateway deploy) is added. That is acceptable for Phase 1 if documented; Azure AD (step 3 in build order) closes the gap additively.

**Disagree only if** the goal is “full Cron-as-a-Service on Azure” (due jobs + webhooks). That would require scheduler + executor + messaging, not job-service alone. For an **Azure deployment path extension** that preserves local Compose, job-service-first is correct.

---

## 2. Spring profile: `azure`

| Item | Plan |
|------|------|
| Profile name | `azure` |
| Activation | `SPRING_PROFILES_ACTIVE=azure` (App Service app setting) |
| Default / local | Keep current root `application.yml` as the **default** (no forced rename). Optional later: extract identical local values into `application-local.yml` — **not required** to preserve behavior. |
| New file (when implementing) | `chrono-job-service/src/main/resources/application-azure.yml` |
| Non-goals | Do not change localhost URLs in default `application.yml`; do not alter `infra/docker/docker-compose.yml` for Azure |

**Azure profile should override (conceptually):**

- `spring.datasource.*` → Azure Database connection string / Key Vault / App Settings
- `management.otlp.tracing.endpoint` (or Application Insights agent / Azure Monitor exporter) → Azure telemetry
- Kafka / Redis: disabled or Azure-native endpoints (see §1)
- Security: Azure AD resource-server config **in addition to** existing API-key flows (additive)

Local `mvn -pl chrono-job-service spring-boot:run` and Compose remain the default path with **zero profile required**.

---

## 3. Database decision

### Schema reality (from `V1__init_chronoflow_schema.sql`)

Postgres-specific constructs in use:

- `UUID` column type / primary keys  
- `BIGSERIAL`  
- `TIMESTAMP WITH TIME ZONE`  
- `CREATE INDEX IF NOT EXISTS`  
- `REFERENCES` FKs  

**Note:** There is **no `JSONB`** in V1 today. Porting risk is UUID / `BIGSERIAL` / timestamptz / `IF NOT EXISTS` dialect — not JSONB. (JSONB may appear in later migrations; Flexible Server still wins for zero-port risk.)

### Option A — Azure Database for PostgreSQL – Flexible Server *(recommended)*

| Pros | Cons |
|------|------|
| **Zero schema / Flyway risk** — same SQL dialect as local Compose Postgres 16 | JD wording may say “Azure SQL”; this is PostgreSQL on Azure, not Azure SQL Database |
| Hibernate `ddl-auto: validate` + existing entities stay valid | Different product SKU/pricing than Azure SQL |
| Same JDBC driver (`org.postgresql`) already on the classpath | Must still secure networking (firewall / VNet / private endpoint) and secrets |
| Matches local mental model and Testcontainers Postgres tests | |

### Option B — Azure SQL Database

| Pros | Cons |
|------|------|
| Matches literal JD keyword **“Azure SQL”** | Must **port** `V1__init_chronoflow_schema.sql` to T-SQL (`UNIQUEIDENTIFIER`, `BIGINT IDENTITY`, `DATETIMEOFFSET`, index syntax, etc.) |
| Native Microsoft SQL ecosystem | Dual dialect maintenance (local Postgres vs Azure SQL) or abandon local Postgres parity |
| | Hibernate dialect switch (`SQLServerDialect`), possible driver/dependency changes |
| | Higher regression risk for Flyway + entities + Testcontainers story |

### Recommendation

**Prefer Azure Database for PostgreSQL – Flexible Server** for this extension: it preserves Flyway V1, JPA entities, and local Compose parity with the least risk.

**Your call:** if the assignment/JD *requires* the product name “Azure SQL Database,” choose Option B and budget an explicit migration-port task + dialect split (profile-specific Flyway locations or a one-time T-SQL V1). This plan will proceed with whichever you confirm.

---

## 4. Build order (implementation sequence)

Do **not** start coding until this plan is approved. When approved, implement in this order so each step is demoable and reversible without breaking local:

### Step 1 — `azure` profile config

- Add `application-azure.yml` (datasource placeholders, management/health, Kafka/Redis stance).
- Externalize secrets via App Settings / Key Vault references — no secrets in git.
- Prove: local default still boots against Compose; `azure` profile fails closed without Azure env (or uses documented env vars only).

### Step 2 — Application Insights (OTel)

- Job-service already wires Micrometer tracing + `opentelemetry-exporter-otlp` and `management.otlp.tracing.endpoint`.
- Under `azure`, point OTLP (or Azure Monitor OpenTelemetry distro / Application Insights Java agent) at Application Insights / Azure Monitor.
- Keep local OTLP → Compose collector (`localhost:4318`) unchanged on default profile.
- Prove: traces/requests visible in Application Insights when profile=`azure`.

### Step 3 — Azure AD auth (additive)

- Add Microsoft Entra ID (Azure AD) as a **resource server** (JWT bearer) **on top of** existing API-key issuance/storage — **do not remove** `TenantService.createApiKey` or API-key header support used locally / by gateway.
- Define which Azure-exposed endpoints require Bearer vs remain open (e.g. health/probes) vs still accept API key for backward compatibility.
- Document interaction: local gateway API-key path unchanged; Azure path can accept Entra JWT and/or API key per agreed matrix.

### Step 4 — Dockerfile for App Service

- Multi-stage Dockerfile for `chrono-job-service` only (build from parent Maven reactor or pre-built jar).
- Target Linux App Service (container) or Web App for Containers.
- Health: reuse Actuator probes already enabled in job-service config.
- Do not replace Compose; Dockerfile is additive under something like `chrono-job-service/Dockerfile` or `infra/azure/`.

### Step 5 — Bicep IaC

- Resource group-scoped (or subscription) template: App Service plan + web app, Flexible Server **or** Azure SQL (per §3 decision), Application Insights, App Settings, Entra app registration inputs as parameters.
- Outputs: app URL, DB FQDN (non-secret), Insights connection name.
- Parameter files for non-prod; secrets via Key Vault or pipeline secret vars — not committed.

### Step 6 — Azure DevOps pipeline

- Build: `mvn -pl chrono-job-service -am package` (or verify).
- Image build/push (ACR) or zip deploy per App Service choice.
- Deploy Bicep + app; set `SPRING_PROFILES_ACTIVE=azure`.
- Optional: smoke stage hitting `/actuator/health` and a tenant create against the Azure URL.

### Step 7 — KQL queries

- Saved queries / workbook snippets for: request failures, dependency (DB) latency, exceptions, auth failures.
- Align with existing SLO thinking (gateway 5xx locally; for Azure job-service focus on request success + DB dependency).

### Step 8 — Docs

- Short `docs/azure/` (or README section): how to run local vs Azure, required App Settings, Entra setup, profile matrix, what is *not* deployed (scheduler/executor/gateway).
- Explicit “local Compose unchanged” checklist.

---

## 5. Out of scope for this Azure path (initially)

- Deploying gateway, auth-service, scheduler, executor to Azure
- Moving Kafka/Redis schedule/execution pipeline to Azure (unless Event Hubs chosen as optional Kafka target)
- Changing `infra/docker/docker-compose.yml` behavior
- Replacing API-key auth for the local demo / e2e scripts

---

## 6. Decisions needed from you before code

1. **DB product:** Flexible Server (Postgres) vs Azure SQL Database — plan recommends **Flexible Server**.
2. **Kafka on Azure job create:** disable / best-effort / Event Hubs — recommend **disable or best-effort under `azure`** for Phase 1 so App Service + DB demos without a message bus.
3. **Azure AD enforcement matrix:** which endpoints require Bearer token vs API key vs public.
4. **Go-ahead** to implement starting at Step 1.

---

## 7. Success criteria (when implementation is done)

- [ ] `docker compose -f infra/docker/docker-compose.yml` + default-profile job-service behave as today  
- [ ] `SPRING_PROFILES_ACTIVE=azure` runs job-service against chosen Azure DB with Flyway applying successfully  
- [ ] Application Insights receives telemetry via OTel-compatible path  
- [ ] Azure AD auth works additively without removing API-key creation/validation code paths  
- [ ] Dockerfile + Bicep + Azure DevOps pipeline can deploy job-service  
- [ ] KQL + docs explain how to operate and what was intentionally not moved  

---

*End of plan — awaiting go-ahead before any code, IaC, or pipeline files are added.*
