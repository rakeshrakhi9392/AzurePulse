# AzurePulse Azure Extension One-Pager

## Problem
Show AzurePulse can run on Azure (App Service + managed Postgres + Insights + Key Vault + CI/CD) without replacing the local Compose platform or forking the product into a separate “Azure-only” codebase.

## What Was Added
- **`azure` Spring profile** on `chrono-job-service`: Flexible Server datasource, Key Vault secrets, Kafka/Redis stance for App Service
- **Application Insights** via Azure Monitor OpenTelemetry Distro (same domain spans as local OTel → Jaeger)
- **Entra ID (Azure AD) admin auth (additive design)**: JWT resource-server scoped to admin tenant APIs; tenant/job API-key flows kept for gateway and local demos
- **Bicep IaC** (`infra/azure/main.bicep`): Linux container App Service, Postgres Flexible Server, Insights, Key Vault + MI role assignment
- **Azure DevOps pipeline** (`azure-pipelines.yml`): path-filtered build/test → ACR → App Service for job-service only
- **KQL pack** (`infra/azure/KQL.md`): tenant/job rates, job-create failure reasons, p95 latency, admin principal identity, Stage 2 custom events
- **Azure OpenAI demo**: `POST /api/v1/jobs/natural` (natural language → validated UNIX cron → existing `JobService.createJob`)

## Why Not a Separate Project
- Reuses the **proven tenant/job domain**, Flyway schema, and cron-utils validation already exercised by Testcontainers
- Reuses **existing OTel instrumentation** (`chronoflow.job.create`, gateway auth/rate-limit events) instead of a parallel telemetry model
- Keeps **local Compose + default profile** as the zero-cost daily path; Azure is an additive profile + IaC + pipeline

## Key Engineering Decisions
- **Postgres Flexible Server over Azure SQL**: V1 migrations use Postgres types (`UUID`, `BIGSERIAL`, `timestamptz`); Flexible Server keeps Flyway/JPA/local Compose parity with zero dialect port
- **Azure AD scoped to admin endpoints**: protects privileged tenant admin surface with Entra JWT while leaving API-key create/validate flows intact for gateway and local demos
- **Pipeline path-filtered to job-service (+ bom/common/pom)**: first Azure cut is one deployable module; unrelated scheduler/executor/gateway changes must not retrigger ACR/App Service deploys

## Docs / Entry Points
- Setup: `AZURE_SETUP.md`
- Deploy / tear-down: `infra/azure/deploy.md`
- Pipeline portal setup: `CICD.md`
- Platform architecture (unchanged): `docs/resume-pack/architecture-one-pager.md`
