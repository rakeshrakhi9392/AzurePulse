package io.chronoflow.job.controller;

import io.chronoflow.job.dto.CreateNaturalJobRequest;
import io.chronoflow.job.dto.JobResponse;
import io.chronoflow.job.service.NaturalLanguageJobService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Azure OpenAI–backed natural-language job create (azure profile only).
 */
@RestController
@RequestMapping("/api/v1/jobs")
@Profile("azure")
@RequiredArgsConstructor
public class NaturalJobController {

    private final NaturalLanguageJobService naturalLanguageJobService;

    @PostMapping("/natural")
    @ResponseStatus(HttpStatus.CREATED)
    public JobResponse createNaturalJob(@Valid @RequestBody CreateNaturalJobRequest request) {
        return naturalLanguageJobService.createJobFromDescription(request);
    }
}
