// AzurePulse — Azure demo stack for chrono-job-service
// DB: Azure Database for PostgreSQL Flexible Server (PLAN.md / AZURE_SETUP.md)
// Secrets: Key Vault + App Service Key Vault references; MI = Key Vault Secrets User

@description('Azure region for all resources.')
param location string = resourceGroup().location

@description('Short prefix for resource names (letters/digits only; keep short — Key Vault max 24 chars).')
@minLength(3)
@maxLength(12)
param namePrefix string = 'cfdemo'

@description('App Service plan SKU. Linux custom containers require Basic B1+ (F1 Free does not support containers).')
@allowed([
  'B1'
  'B2'
  'F1'
])
param appServiceSkuName string = 'B1'

@description('PostgreSQL Flexible Server compute SKU (Burstable B1ms is the cheapest).')
@allowed([
  'Standard_B1ms'
  'Standard_B2s'
])
param postgresSkuName string = 'Standard_B1ms'

@description('PostgreSQL major version (matches local Compose Postgres 16).')
@allowed([
  '15'
  '16'
])
param postgresVersion string = '16'

@description('PostgreSQL storage size in GB (Flexible Server minimum is 32).')
@minValue(32)
param postgresStorageGb int = 32

@description('PostgreSQL admin login (non-secret).')
@minLength(3)
param postgresAdminUsername string = 'chronoadmin'

@description('PostgreSQL admin password. Pass via --parameters; do not commit.')
@secure()
@minLength(8)
param postgresAdminPassword string

@description('Database name created on the Flexible Server.')
param postgresDatabaseName string = 'chronoflow'

@description('Container image for chrono-job-service (Docker Hub, ACR, or other public registry).')
param containerImage string = 'chronoflow/chrono-job-service:latest'

@description('Container listen port (matches Dockerfile SERVER_PORT / EXPOSE).')
param containerPort int = 8081

@description('Optional unique suffix. Defaults to a short hash of the resource group id.')
param uniqueSuffix string = take(uniqueString(resourceGroup().id), 6)

// Built names (parameterized + suffix for cheap create/destroy cycles)
var appServicePlanName = '${namePrefix}-plan-${uniqueSuffix}'
var webAppName = '${namePrefix}-job-${uniqueSuffix}'
var postgresServerName = '${namePrefix}-pg-${uniqueSuffix}'
var keyVaultName = take('${namePrefix}kv${uniqueSuffix}', 24)
var appInsightsName = '${namePrefix}-ai-${uniqueSuffix}'
var logAnalyticsName = '${namePrefix}-law-${uniqueSuffix}'

// Built-in RBAC: Key Vault Secrets User (data-plane get/list secrets)
var keyVaultSecretsUserRoleId = '4633458b-17de-408a-b874-0445c86b69e6'

resource logAnalytics 'Microsoft.OperationalInsights/workspaces@2022-10-01' = {
  name: logAnalyticsName
  location: location
  properties: {
    sku: {
      name: 'PerGB2018'
    }
    retentionInDays: 30
    publicNetworkAccessForIngestion: 'Enabled'
    publicNetworkAccessForQuery: 'Enabled'
  }
}

resource appInsights 'Microsoft.Insights/components@2020-02-02' = {
  name: appInsightsName
  location: location
  kind: 'web'
  properties: {
    Application_Type: 'web'
    WorkspaceResourceId: logAnalytics.id
    IngestionMode: 'LogAnalytics'
    publicNetworkAccessForIngestion: 'Enabled'
    publicNetworkAccessForQuery: 'Enabled'
  }
}

resource keyVault 'Microsoft.KeyVault/vaults@2023-07-01' = {
  name: keyVaultName
  location: location
  properties: {
    sku: {
      family: 'A'
      name: 'standard'
    }
    tenantId: subscription().tenantId
    enableRbacAuthorization: true
    enableSoftDelete: true
    softDeleteRetentionInDays: 7
    // false so RG delete + purge can reclaim the name between demo sessions
    enablePurgeProtection: false
    publicNetworkAccess: 'Enabled'
    networkAcls: {
      defaultAction: 'Allow'
      bypass: 'AzureServices'
    }
  }
}

resource secretPostgresPassword 'Microsoft.KeyVault/vaults/secrets@2023-07-01' = {
  parent: keyVault
  name: 'spring-datasource-password'
  properties: {
    value: postgresAdminPassword
    contentType: 'text/plain'
  }
}

resource secretAppInsightsConnection 'Microsoft.KeyVault/vaults/secrets@2023-07-01' = {
  parent: keyVault
  name: 'applicationinsights-connection-string'
  properties: {
    value: appInsights.properties.ConnectionString
    contentType: 'text/plain'
  }
}

resource postgres 'Microsoft.DBforPostgreSQL/flexibleServers@2023-12-01-preview' = {
  name: postgresServerName
  location: location
  sku: {
    name: postgresSkuName
    tier: 'Burstable'
  }
  properties: {
    version: postgresVersion
    administratorLogin: postgresAdminUsername
    administratorLoginPassword: postgresAdminPassword
    storage: {
      storageSizeGB: postgresStorageGb
    }
    backup: {
      backupRetentionDays: 7
      geoRedundantBackup: 'Disabled'
    }
    highAvailability: {
      mode: 'Disabled'
    }
    network: {
      publicNetworkAccess: 'Enabled'
    }
  }
}

// 0.0.0.0–0.0.0.0 allows other Azure services (including App Service) to reach the server.
resource postgresFirewallAzure 'Microsoft.DBforPostgreSQL/flexibleServers/firewallRules@2023-12-01-preview' = {
  parent: postgres
  name: 'AllowAzureServices'
  properties: {
    startIpAddress: '0.0.0.0'
    endIpAddress: '0.0.0.0'
  }
}

resource postgresDatabase 'Microsoft.DBforPostgreSQL/flexibleServers/databases@2023-12-01-preview' = {
  parent: postgres
  name: postgresDatabaseName
  properties: {
    charset: 'UTF8'
    collation: 'en_US.utf8'
  }
}

resource appServicePlan 'Microsoft.Web/serverfarms@2023-12-01' = {
  name: appServicePlanName
  location: location
  kind: 'linux'
  sku: {
    name: appServiceSkuName
  }
  properties: {
    reserved: true
  }
}

resource webApp 'Microsoft.Web/sites@2023-12-01' = {
  name: webAppName
  location: location
  kind: 'app,linux,container'
  identity: {
    type: 'SystemAssigned'
  }
  properties: {
    serverFarmId: appServicePlan.id
    httpsOnly: true
    siteConfig: {
      linuxFxVersion: 'DOCKER|${containerImage}'
      alwaysOn: appServiceSkuName != 'F1'
      ftpsState: 'Disabled'
      minTlsVersion: '1.2'
      healthCheckPath: '/actuator/health'
      appCommandLine: ''
    }
  }
}

// App Service MI → Key Vault Secrets User (no stored credential)
resource webAppKeyVaultSecretsUser 'Microsoft.Authorization/roleAssignments@2022-04-01' = {
  name: guid(keyVault.id, webApp.id, keyVaultSecretsUserRoleId)
  scope: keyVault
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', keyVaultSecretsUserRoleId)
    principalId: webApp.identity.principalId
    principalType: 'ServicePrincipal'
  }
}

// App settings after role assignment so Key Vault references resolve
resource webAppAppSettings 'Microsoft.Web/sites/config@2023-12-01' = {
  parent: webApp
  name: 'appsettings'
  dependsOn: [
    webAppKeyVaultSecretsUser
    secretPostgresPassword
    secretAppInsightsConnection
    postgres
    postgresDatabase
  ]
  properties: {
    SPRING_PROFILES_ACTIVE: 'azure'
    WEBSITES_PORT: string(containerPort)
    WEBSITES_CONTAINER_START_TIME_LIMIT: '1800'
    DOCKER_ENABLE_CI: 'false'

    AZURE_KEYVAULT_ENDPOINT: keyVault.properties.vaultUri
    AZURE_POSTGRES_HOST: postgres.properties.fullyQualifiedDomainName
    AZURE_POSTGRES_PORT: '5432'
    AZURE_POSTGRES_DATABASE: postgresDatabaseName
    AZURE_POSTGRES_USERNAME: postgresAdminUsername

    // Key Vault references — not raw secret values in App Settings
    SPRING_DATASOURCE_PASSWORD: '@Microsoft.KeyVault(VaultName=${keyVault.name};SecretName=${secretPostgresPassword.name})'
    APPLICATIONINSIGHTS_CONNECTION_STRING: '@Microsoft.KeyVault(VaultName=${keyVault.name};SecretName=${secretAppInsightsConnection.name})'
  }
}

output resourceGroupName string = resourceGroup().name
output webAppName string = webApp.name
output webAppHostname string = webApp.properties.defaultHostName
output webAppUrl string = 'https://${webApp.properties.defaultHostName}'
output webAppPrincipalId string = webApp.identity.principalId
output postgresFqdn string = postgres.properties.fullyQualifiedDomainName
output postgresDatabaseName string = postgresDatabaseName
output postgresAdminUsername string = postgresAdminUsername
output keyVaultName string = keyVault.name
output keyVaultUri string = keyVault.properties.vaultUri
output applicationInsightsName string = appInsights.name
output applicationInsightsConnectionStringSecret string = secretAppInsightsConnection.name
output containerImageConfigured string = containerImage
