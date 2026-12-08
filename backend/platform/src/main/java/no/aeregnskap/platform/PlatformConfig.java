package no.aeregnskap.platform;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Felles bønner for alle moduler. */
@Configuration(proxyBeanMethods = false)
class PlatformConfig {

    /** All tid hentes fra denne klokken (UTC), så testene kan styre tiden. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
