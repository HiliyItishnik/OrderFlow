package io.orderflow.common.web;

import java.util.Map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Logging is initialized before Spring creates auto-configuration beans. */
public final class LoggingEnvironmentPostProcessor implements EnvironmentPostProcessor {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        environment.getPropertySources().addLast(new MapPropertySource("orderflowLoggingDefaults", Map.of(
                "logging.structured.format.console", "logstash",
                "logging.structured.json.add.service", "${spring.application.name:orderflow}",
                "spring.main.banner-mode", "off",
                "spring.reactor.context-propagation", "auto"
        )));
    }
}
