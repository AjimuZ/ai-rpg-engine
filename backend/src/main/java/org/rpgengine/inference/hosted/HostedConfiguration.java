package org.rpgengine.inference.hosted;

import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.ProfileResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Installs the hosted text adapters when {@code engine.inference.gateway.url} is set; the same setting makes the neutral
 * package put the slot routing port in front of every adapter. Both adapters exist whatever the owner configured in the
 * gateway: one without a destination reports {@code destination-not-configured} and sends nothing. This is the only
 * place that exposes the package, so no other package needs to name a type of it.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(HostedConfiguration.Configured.class)
class HostedConfiguration {
    /** A blank value counts as unset. Read here rather than in an expression, which could echo the value. */
    static final class Configured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String url = context.getEnvironment().getProperty(HostedSettings.GATEWAY_URL);
            return url != null && !url.isBlank();
        }
    }

    /**
     * @param environment source of the gateway's address
     * @return the reader of the gateway's status; Spring closes it at shutdown
     */
    @Bean
    GatewayStatusClient hostedDestinations(Environment environment) {
        return new GatewayStatusClient(HostedSettings.from(environment));
    }

    /**
     * @param environment source of {@code engine.inference.hosted.*}
     * @param profiles resolves each task's slot against the owner's assignment and the provider's list
     * @param destinations what the owner configured in the gateway
     * @return the adapter of the chat completions API; Spring starts and stops it as a {@code SmartLifecycle}
     */
    @Bean
    HostedTaskAdapter openAiTaskAdapter(Environment environment, ProfileResolver profiles,
            HostedDestinations destinations) {
        HostedSettings settings = HostedSettings.from(environment);
        return new HostedTaskAdapter(settings, new OpenAiChatProtocol(settings.genericDialect()), profiles, destinations);
    }

    /**
     * @param environment source of {@code engine.inference.hosted.*}
     * @param profiles resolves each task's slot against the owner's assignment and the provider's list
     * @param destinations what the owner configured in the gateway
     * @return the adapter of the Messages API; Spring starts and stops it as a {@code SmartLifecycle}
     */
    @Bean
    HostedTaskAdapter anthropicTaskAdapter(Environment environment, ProfileResolver profiles,
            HostedDestinations destinations) {
        return new HostedTaskAdapter(HostedSettings.from(environment), new AnthropicMessagesProtocol(), profiles,
                destinations);
    }
}
