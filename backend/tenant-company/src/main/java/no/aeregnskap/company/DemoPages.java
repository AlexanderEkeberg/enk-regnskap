package no.aeregnskap.company;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import no.aeregnskap.platform.DemoValue;

/**
 * Sider som ennå ikke har backend (fakturaer, regnskap, bank …) vises med eksempeldata mens
 * fase B–D bygges. Serveren bestemmer om de vises. Er de på, nekter appen å starte i produksjon.
 */
@Configuration(proxyBeanMethods = false)
class DemoPages {

    private final boolean enabled;

    DemoPages(@Value("${regnskap.demo-pages:true}") boolean enabled) {
        this.enabled = enabled;
    }

    boolean enabled() {
        return enabled;
    }

    @Bean
    DemoValue demoPagesValue() {
        return new DemoValue("DEMO_PAGES", enabled,
            "Slå av sidene med eksempeldata (DEMO_PAGES=false) når sidene har ekte data.");
    }
}
