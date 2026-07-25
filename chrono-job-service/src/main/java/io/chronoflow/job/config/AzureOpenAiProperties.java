package io.chronoflow.job.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Azure OpenAI settings for natural-language → cron.
 * Populated from Key Vault secrets (hyphen names → dotted properties):
 * {@code azure-openai-endpoint}, {@code azure-openai-api-key},
 * {@code azure-openai-deployment-name}.
 */
@ConfigurationProperties(prefix = "azure.openai")
public record AzureOpenAiProperties(
        String endpoint,
        String apiKey,
        String deploymentName
) {
    public boolean isConfigured() {
        return isPresent(endpoint) && isPresent(apiKey) && isPresent(deploymentName);
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }
}
