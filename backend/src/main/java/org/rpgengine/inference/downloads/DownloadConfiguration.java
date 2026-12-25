package org.rpgengine.inference.downloads;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Installs {@link org.rpgengine.inference.ModelDownloads} when {@code engine.inference.model-downloads.url} is set, which
 * the launcher's start with a local backend does. Without it nothing here exists and nothing can be downloaded.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(DownloadConfiguration.Configured.class)
class DownloadConfiguration {
    /** A blank value counts as unset. Read here rather than in an expression, which could echo the value. */
    static final class Configured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String url = context.getEnvironment().getProperty(DownloadSettings.URL);
            return url != null && !url.isBlank();
        }
    }

    /**
     * @param environment source of the service's address
     * @return the client, closed when the application stops; building it contacts nothing
     */
    @Bean
    DownloadClient modelDownloads(Environment environment) {
        return new DownloadClient(DownloadSettings.from(environment));
    }
}
