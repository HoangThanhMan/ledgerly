package dev.ledgerly.shared.runtime;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Checks {@code ledgerly.roles} before anything starts, so a misspelt role stops the instance, and turns off the API
 * documentation in an instance that does not serve the API.
 */
class RoleEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!AppRole.of(environment).contains(AppRole.API)) {
            environment
                    .getPropertySources()
                    .addFirst(new MapPropertySource(
                            "ledgerly-roles",
                            Map.of("springdoc.api-docs.enabled", "false", "springdoc.swagger-ui.enabled", "false")));
        }
    }

    /** After the configuration files are read. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
