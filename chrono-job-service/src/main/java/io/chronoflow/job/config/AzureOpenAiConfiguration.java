package io.chronoflow.job.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("azure")
@EnableConfigurationProperties(AzureOpenAiProperties.class)
public class AzureOpenAiConfiguration {
}
