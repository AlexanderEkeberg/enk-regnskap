package no.aeregnskap;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Sjekker at modulene bare bruker hverandres offentlige API-er, og at det ikke finnes
 * sykluser mellom dem. Feiler bygget hvis noen bryter en modulgrense.
 */
class ModuleStructureTest {

    private final ApplicationModules modules = ApplicationModules.of(RegnskapApplication.class);

    @Test
    void modulgrenserHolder() {
        modules.verify();
    }

    @Test
    void skrivModuldokumentasjon() {
        new Documenter(modules).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();
    }
}
