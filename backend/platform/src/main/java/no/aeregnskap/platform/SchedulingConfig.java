package no.aeregnskap.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Slår på planlagte jobber (outbox osv.). Kan slås av i tester med {@code regnskap.scheduling.enabled=false}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "regnskap.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
class SchedulingConfig {
}
