package org.rpgengine.inference.claude;

import java.time.Clock;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.SelectedRuntime;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Creates the adapter when {@code engine.inference.runtime} selects this runtime. This is the only place that exposes
 * the package, so no other package needs to name a type of it.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(SelectedRuntime.ClaudeSelected.class)
class ClaudeConfiguration {
    /**
     * @param environment source of {@code engine.inference.claude.*}
     * @param runtime the validated selection; it refuses contradictory settings before this adapter exists
     * @param profiles resolves each task's slot against the owner's assignment and the qualified pairs
     * @return the adapter; Spring starts and stops it as a {@code SmartLifecycle}
     */
    @Bean
    ClaudeTaskAdapter claudeTaskAdapter(Environment environment, SelectedRuntime runtime, ProfileResolver profiles) {
        ClaudeSettings settings = ClaudeSettings.from(environment, runtime.billing());
        return new ClaudeTaskAdapter(settings, profiles, settings.connector(), Clock.systemUTC());
    }
}
