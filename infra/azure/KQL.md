# Application Insights KQL — chrono-job-service

Paste these into the **Logs** blade of the Application Insights resource created by [`main.bicep`](main.bicep) (or pin each as a workbook / dashboard tile).

Signals they assume (azure profile + Azure Monitor OpenTelemetry Distro):

| Signal | Source |
|--------|--------|
| `POST /api/v1/tenants`, `POST /api/v1/jobs`, `GET|POST /api/v1/admin/tenants` | Auto-instrumented HTTP `requests` |
| `chronoflow.job.create` | Domain span in `JobService` → usually `dependencies` (also searchable via `customDimensions["chronoflow.event"]` = `JOB_CREATED`) |
| Cron vs tenant-not-found failures | `BadRequestException` / `NotFoundException` → `exceptions.outerMessage` + HTTP `resultCode` |
| Entra JWT identity | `user_AuthenticatedId` / OTel `enduser.id` on authenticated requests |
| Stage 2 custom events | `chronoflow.event` = `JOB_CREATED`, `API_KEY_VALIDATION_FAILED`, `RATE_LIMIT_REJECTED` |

---

## 1. Tenant vs job creation rate (last 24h)

```kusto
// Ops: is tenant onboarding keeping up with job definition traffic, or did job create suddenly spike/drop?
requests
| where timestamp > ago(24h)
| where name in ("POST /api/v1/tenants", "POST /api/v1/jobs")
| extend creationType = iff(name == "POST /api/v1/tenants", "tenant_create", "job_create")
| summarize creations = count() by creationType, bin(timestamp, 1h)
| render timechart
```

---

## 2. POST /api/v1/jobs failure rate by reason (cron vs downstream)

```kusto
// Ops: separate bad cron input (client) from missing tenant / 5xx (data or Kafka publish path) when job create is failing.
let jobCreates = requests
| where timestamp > ago(24h)
| where name == "POST /api/v1/jobs";
let total = toscalar(jobCreates | count);
jobCreates
| where success == false
| join kind=leftouter (
    exceptions
    | where timestamp > ago(24h)
    | summarize outerMessage = any(outerMessage) by operation_Id
) on operation_Id
| extend failureReason = case(
    outerMessage has "Invalid cron expression", "cron_validation",
    outerMessage has "Tenant not found", "tenant_not_found",
    outerMessage has "Failed to serialize job-created event", "kafka_serialize",
    resultCode == "400", "bad_request_other",
    resultCode == "404", "not_found_other",
    resultCode startswith "5", "downstream_or_server_error",
    strcat("http_", resultCode)
)
| summarize failures = count() by failureReason
| extend failureRate = round(todouble(failures) / todouble(total), 4)
| order by failures desc
```

---

## 3. P95 latency — job create vs tenant create (side by side)

```kusto
// Ops: one glance at whether job create (DB + optional Kafka) is slower than tenant create under the same Azure footprint.
requests
| where timestamp > ago(24h)
| where name in ("POST /api/v1/tenants", "POST /api/v1/jobs")
| summarize
    tenantCreate_p95_ms = percentileif(duration, 95, name == "POST /api/v1/tenants"),
    jobCreate_p95_ms = percentileif(duration, 95, name == "POST /api/v1/jobs"),
    tenantCreate_count = countif(name == "POST /api/v1/tenants"),
    jobCreate_count = countif(name == "POST /api/v1/jobs")
```

---

## 4. `/api/v1/admin/tenants` by authenticated principal (Entra JWT)

```kusto
// Ops: proves Azure AD JWT auth is stamping caller identity on the admin tenants API (who hit it, how often).
requests
| where timestamp > ago(24h)
| where name has "/api/v1/admin/tenants" or url has "/api/v1/admin/tenants"
| extend principal = coalesce(
    user_AuthenticatedId,
    tostring(customDimensions["enduser.id"]),
    "unauthenticated_or_missing_claim"
)
| summarize requestCount = count() by principal, name, resultCode
| order by requestCount desc
```


---

## 5. Stage 2 custom events over time (JOB_CREATED / API-key / rate-limit)

```kusto
// Ops: domain reliability events from Stage 2 — job creates vs API-key denials vs rate-limit rejects, by hour.
union isfuzzy=true dependencies, traces, requests
| where timestamp > ago(24h)
| extend eventType = coalesce(
    tostring(customDimensions["chronoflow.event"]),
    case(
        name == "chronoflow.job.create" or message has "JOB_CREATED", "JOB_CREATED",
        name has "api_key_validation_failed" or message has "API_KEY_VALIDATION_FAILED", "API_KEY_VALIDATION_FAILED",
        name has "rate_limit_rejected" or message has "RATE_LIMIT_REJECTED", "RATE_LIMIT_REJECTED",
        ""
    )
)
| where eventType in ("JOB_CREATED", "API_KEY_VALIDATION_FAILED", "RATE_LIMIT_REJECTED")
| summarize eventCount = count() by eventType, bin(timestamp, 1h)
| render timechart
```
