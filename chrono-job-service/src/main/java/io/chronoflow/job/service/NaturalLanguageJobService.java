package io.chronoflow.job.service;

import io.chronoflow.job.dto.CreateJobRequest;
import io.chronoflow.job.dto.CreateNaturalJobRequest;
import io.chronoflow.job.dto.JobResponse;
import io.chronoflow.job.exception.BadRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Azure AI demo path: natural-language description → UNIX cron → {@link JobService#createJob}.
 */
@Service
@Profile("azure")
@RequiredArgsConstructor
public class NaturalLanguageJobService {

    private final AzureOpenAiCronTranslator cronTranslator;
    private final JobService jobService;

    @Transactional
    public JobResponse createJobFromDescription(CreateNaturalJobRequest request) {
        String cron = cronTranslator.toUnixCron(request.description());
        try {
            jobService.validateUnixCron(cron);
        } catch (BadRequestException ex) {
            throw new BadRequestException(
                    "Azure OpenAI returned an invalid UNIX cron expression: '" + cron + "'. "
                            + "Refine the description (e.g. 'every day at 9am') and try again."
            );
        }

        String name = truncateName(request.description());
        return jobService.createJob(new CreateJobRequest(
                request.tenantId(),
                name,
                cron,
                request.targetUrl()
        ));
    }

    private static String truncateName(String description) {
        String trimmed = description.trim();
        return trimmed.length() <= 140 ? trimmed : trimmed.substring(0, 140);
    }
}
