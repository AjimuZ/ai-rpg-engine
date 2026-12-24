package org.rpgengine.inference;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Puts the slot routing port in front of every adapter as the installation's task port, as soon as an address of a
 * second backend is configured: the local model server's or the gateway's. Without either, nothing here exists and
 * exactly one port stays selected.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(TaskPortRoutingConfiguration.SecondBackend.class)
class TaskPortRoutingConfiguration {
    /** Address settings that each bring text adapters beside the selected runtime. */
    private static final List<String> ADDRESSES = List.of("engine.inference.local.url", "engine.inference.gateway.url");

    /** A blank value counts as unset. Read here rather than in an expression, which could echo the value. */
    static final class SecondBackend implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            Environment environment = context.getEnvironment();
            return ADDRESSES.stream().map(environment::getProperty).anyMatch(url -> url != null && !url.isBlank());
        }
    }

    /**
     * @param adapters every other task port of this installation; Spring leaves this bean out of its own list
     * @param profiles names the backend assigned to a task's slot
     * @return the port the engine submits to
     */
    @Bean
    @Primary
    SlotRoutingTaskPort slotRoutingTaskPort(List<NarrationTaskPort> adapters, ProfileResolver profiles) {
        return new SlotRoutingTaskPort(adapters, profiles);
    }
}
