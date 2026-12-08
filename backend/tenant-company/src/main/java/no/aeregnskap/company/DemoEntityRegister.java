package no.aeregnskap.company;

import java.util.Map;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import no.aeregnskap.platform.DemoValue;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "regnskap.company.register-mode", havingValue = "demo", matchIfMissing = true)
class DemoEntityRegister {

    private static final String SOURCE = "Demodata for Enhetsregisteret";

    private static final Map<String, EntityRegister.Entry> ENTRIES = Map.of(
        "999000029", new EntityRegister.Entry("999000029", "Eksempel ENK", "ENK", false, true, SOURCE, "Eksempelveien 1", "0150", "Oslo"),
        "999000045", new EntityRegister.Entry("999000045", "Testforetak ENK", "ENK", false, false, SOURCE, "Eksempelveien 1", "0150", "Oslo"),
        "999000053", new EntityRegister.Entry("999000053", "Eksempel AS", "AS", false, true, SOURCE, "Eksempelveien 1", "0150", "Oslo")
    );

    @Bean
    EntityRegister entityRegister() {
        return orgNumber -> {
            if (orgNumber.startsWith("998")) {
                return Optional.of(new EntityRegister.Entry(orgNumber, "Demoforetak ENK", "ENK", false, false, SOURCE, "Eksempelveien 1", "0150", "Oslo"));
            }
            return Optional.ofNullable(ENTRIES.get(orgNumber));
        };
    }

    @Bean
    DemoValue demoEntityRegisterValue() {
        return new DemoValue("ENTITY_REGISTER", true, "Koble til det åpne Enhetsregisteret før produksjon.");
    }
}
