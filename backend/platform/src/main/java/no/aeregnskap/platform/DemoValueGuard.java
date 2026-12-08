package no.aeregnskap.platform;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stopper oppstart i produksjon hvis en demo-verdi fortsatt er i bruk. Lokalt og i test logges
 * bare en advarsel per demo-verdi.
 */
@Component
class DemoValueGuard implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(DemoValueGuard.class);

    private final List<DemoValue> demoValues;
    private final String environment;

    DemoValueGuard(List<DemoValue> demoValues, @Value("${regnskap.environment:local}") String environment) {
        this.demoValues = demoValues;
        this.environment = environment;
    }

    @Override
    public void afterSingletonsInstantiated() {
        List<DemoValue> active = demoValues.stream().filter(DemoValue::active).toList();
        if (active.isEmpty()) {
            return;
        }
        if ("prod".equals(environment)) {
            StringBuilder sb = new StringBuilder("Demo-verdier er fortsatt i bruk i produksjon:");
            active.forEach(d -> sb.append("\n  - ").append(d.name()).append(": ").append(d.whatToDo()));
            throw new IllegalStateException(sb.toString());
        }
        active.forEach(d -> log.warn("Demo-verdi i bruk: {} ({})", d.name(), d.whatToDo()));
    }
}
