package io.chronoflow.job.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CreateNaturalJobRequest(
        @NotNull UUID tenantId,
        @NotBlank @Size(max = 500) String description,
        @NotBlank @Size(max = 1000) String targetUrl
) {
}
