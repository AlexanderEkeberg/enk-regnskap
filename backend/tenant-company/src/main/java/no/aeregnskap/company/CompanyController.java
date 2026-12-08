package no.aeregnskap.company;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/company")
class CompanyController {

    private final Companies companies;
    private final DemoPages demoPages;

    CompanyController(Companies companies, DemoPages demoPages) {
        this.companies = companies;
        this.demoPages = demoPages;
    }

    record OrgRequest(String orgNumber) {
    }

    @GetMapping
    Companies.Company company() {
        return companies.approvedCompany();
    }

    @GetMapping("/features")
    Map<String, Boolean> features() {
        var result = new java.util.HashMap<>(companies.enabledFeatures());
        result.put("demoPages", demoPages.enabled());
        // Bryteren i drift er ikke nok alene: uten DEMO_PAGES vises aldri eksempeldata
        companies.sketchPages().forEach((page, on) -> result.put(page, on && demoPages.enabled()));
        return result;
    }

    @GetMapping("/activity")
    Map<String, Long> activity() {
        return Map.of("events", companies.activity());
    }

    @GetMapping("/onboarding")
    Companies.Onboarding onboarding() {
        return companies.onboarding();
    }

    @PostMapping("/lookup")
    EntityRegister.Entry lookup(@RequestBody OrgRequest request) {
        return companies.lookup(request.orgNumber());
    }

    @PostMapping("/onboarding")
    @ResponseStatus(HttpStatus.CREATED)
    Companies.Company register(@RequestBody OrgRequest request) {
        return companies.register(request.orgNumber());
    }

    @ExceptionHandler(CompanyAccessException.class)
    ResponseEntity<Map<String, String>> companyError(CompanyAccessException error) {
        return ResponseEntity.status(error.status).body(Map.of("code", error.code, "message", error.getMessage()));
    }
}
