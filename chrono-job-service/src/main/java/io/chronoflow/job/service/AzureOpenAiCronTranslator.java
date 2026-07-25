package io.chronoflow.job.service;

import com.azure.ai.openai.OpenAIClient;
import com.azure.ai.openai.OpenAIClientBuilder;
import com.azure.ai.openai.models.ChatCompletions;
import com.azure.ai.openai.models.ChatCompletionsOptions;
import com.azure.ai.openai.models.ChatRequestMessage;
import com.azure.ai.openai.models.ChatRequestSystemMessage;
import com.azure.ai.openai.models.ChatRequestUserMessage;
import com.azure.core.credential.AzureKeyCredential;
import io.chronoflow.job.config.AzureOpenAiProperties;
import io.chronoflow.job.exception.BadRequestException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Calls Azure OpenAI to turn a plain-English schedule into a 5-field UNIX cron expression.
 * Endpoint, API key, and deployment name come from Key Vault (see {@link AzureOpenAiProperties}).
 */
@Slf4j
@Service
@Profile("azure")
@RequiredArgsConstructor
public class AzureOpenAiCronTranslator {

    private static final String SYSTEM_PROMPT = """
            You convert plain-English job schedules into UNIX cron expressions (5 fields:
            minute hour day-of-month month day-of-week).
            Reply with ONLY the cron expression — no markdown, no explanation, no quotes.
            Examples: "every day at 9am" → 0 9 * * * ; "every Monday at noon" → 0 12 * * 1
            """;

    private final AzureOpenAiProperties properties;

    public String toUnixCron(String description) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "Azure OpenAI is not configured. Store Key Vault secrets "
                            + "azure-openai-endpoint, azure-openai-api-key, and azure-openai-deployment-name."
            );
        }

        OpenAIClient client = new OpenAIClientBuilder()
                .endpoint(properties.endpoint().trim())
                .credential(new AzureKeyCredential(properties.apiKey().trim()))
                .buildClient();

        List<ChatRequestMessage> messages = List.of(
                new ChatRequestSystemMessage(SYSTEM_PROMPT),
                new ChatRequestUserMessage(description.trim())
        );
        ChatCompletionsOptions options = new ChatCompletionsOptions(messages);
        options.setMaxTokens(32);
        options.setTemperature(0.0);

        ChatCompletions completions = client.getChatCompletions(
                properties.deploymentName().trim(),
                options
        );
        if (completions.getChoices() == null || completions.getChoices().isEmpty()
                || completions.getChoices().get(0).getMessage() == null
                || completions.getChoices().get(0).getMessage().getContent() == null) {
            throw new BadRequestException(
                    "Azure OpenAI returned an empty response for the schedule description."
            );
        }

        String raw = completions.getChoices().get(0).getMessage().getContent();
        String cron = sanitizeCronResponse(raw);
        log.info("AZURE_OPENAI_CRON_TRANSLATED description='{}' cron='{}'", description, cron);
        return cron;
    }

    static String sanitizeCronResponse(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.startsWith("```")) {
            text = text.replaceAll("^```(?:cron|text)?\\s*", "").replaceAll("```\\s*$", "").trim();
        }
        String firstLine = text.lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .findFirst()
                .orElse("");
        return firstLine.replace("`", "").trim();
    }
}
