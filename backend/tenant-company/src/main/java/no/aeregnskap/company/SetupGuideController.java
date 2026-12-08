package no.aeregnskap.company;

import java.util.UUID;
import java.util.function.Function;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.web.ApiProblem;

@RestController
@RequestMapping("/api/v1/company/setup-guide")
class SetupGuideController {

    enum Status { NEW, ACTIVE, PAUSED, HIDDEN, DONE }

    record Guide(Status status, int step, int version) { }

    private final JdbcClient jdbc;
    private final CompanyContext context;
    private final FeatureService features;

    SetupGuideController(JdbcClient jdbc, CompanyContext context, FeatureService features) {
        this.jdbc = jdbc;
        this.context = context;
        this.features = features;
    }

    @GetMapping
    Guide get() {
        return inCompany(company -> jdbc.sql("SELECT status, step, version FROM company_setup_guide WHERE company_id = ?")
            .param(company)
            .query((rs, row) -> new Guide(Status.valueOf(rs.getString("status")), rs.getInt("step"), rs.getInt("version")))
            .optional().orElseGet(() -> new Guide(Status.NEW, 1, 0)));
    }

    @PutMapping
    Guide save(@RequestBody Guide guide) {
        if (guide.step() < 1 || guide.step() > 3 || guide.status() == null || guide.status() == Status.NEW
            || (guide.status() == Status.DONE && guide.step() != 3) || guide.version() < 0) {
            throw ApiProblem.invalid("INVALID_GUIDE", "Velg et gyldig steg i oppsettsguiden.");
        }
        return inCompany(company -> {
            int changed = guide.version() == 0
                ? jdbc.sql("""
                    INSERT INTO company_setup_guide (company_id, status, step, version) VALUES (?, ?, ?, 1)
                    ON CONFLICT (company_id) DO NOTHING
                    """).params(company, guide.status().name(), guide.step()).update()
                : jdbc.sql("""
                    UPDATE company_setup_guide SET status = ?, step = ?, version = version + 1
                    WHERE company_id = ? AND version = ?
                    """).params(guide.status().name(), guide.step(), company, guide.version()).update();
            if (changed == 0) {
                throw ApiProblem.conflict("STALE_VERSION", "Guiden er endret i en annen fane. Prøv igjen.");
            }
            return new Guide(guide.status(), guide.step(), guide.version() + 1);
        });
    }

    private <T> T inCompany(Function<UUID, T> callback) {
        return context.withApprovedCompany(company -> {
            if (!features.enabled("oppsettsguide") || !features.enabled("fakturering")) {
                throw ApiProblem.featureOff();
            }
            return callback.apply(company);
        });
    }
}
