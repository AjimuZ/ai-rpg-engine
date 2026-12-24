package org.rpgengine.inference.image;

import org.rpgengine.inference.HostedDestinations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Installs the two image backends behind the gateway when {@code engine.inference.gateway.url} is set: the hosted images
 * API and an owner-run Forge or A1111 server. Each uses the gateway destination of its own name. Both exist whatever the
 * owner configured there; a job for a missing destination fails with a fixed code. Neither receives a job unless the image
 * slot names it, so an unassigned slot can never reach a paid service.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(HostedImageConfiguration.Configured.class)
class HostedImageConfiguration {
    private static final String GATEWAY_URL = "engine.inference.gateway.url";
    private static final String QUALITY = "engine.inference.hosted.image-quality";

    /** A blank value counts as unset. Read here rather than in an expression, which could echo the value. */
    static final class Configured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String url = context.getEnvironment().getProperty(GATEWAY_URL);
            return url != null && !url.isBlank();
        }
    }

    /**
     * @param environment source of the gateway's address and the picture quality
     * @param destinations what the owner configured in the gateway
     * @return the port over the hosted images API; building it contacts nothing
     */
    @Bean
    OpenAiImageAdapter openAiImageAdapter(Environment environment, HostedDestinations destinations) {
        String gateway = gateway(environment);
        String quality = environment.getProperty(QUALITY, "").strip();
        try {
            return new OpenAiImageAdapter(OpenAiImageSettings.of(gateway, quality.isEmpty()
                    ? OpenAiImageSettings.DEFAULT_QUALITY : quality), destinations);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException(QUALITY + " must be auto, low, medium, high, xhigh or max");
        }
    }

    /**
     * @param environment source of the gateway's address
     * @param destinations what the owner configured in the gateway
     * @return the port over an owner-run server; building it contacts nothing
     */
    @Bean
    A1111ImageAdapter a1111ImageAdapter(Environment environment, HostedDestinations destinations) {
        return new A1111ImageAdapter(A1111Settings.of(gateway(environment), A1111ImageAdapter.BACKEND), destinations);
    }

    private static String gateway(Environment environment) {
        try {
            return A1111Settings.origin(environment.getProperty(GATEWAY_URL));
        } catch (IllegalArgumentException invalid) {
            // Thrown anew, because the message must name the setting; it never held the value.
            throw new IllegalStateException(GATEWAY_URL + " must be an http or https URL with a host and no path");
        }
    }
}
