package no.aeregnskap.accounting;

import java.time.Year;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.identity.IdentityConfirmation;
import no.aeregnskap.platform.web.ApiProblem;

@RestController
@RequestMapping("/api/v1/accounting")
class AccountingController {

    private final Reports reports;
    private final SaftExport saft;
    private final VatReturns vatReturns;
    private final IdentityConfirmation confirmation;

    AccountingController(Reports reports, SaftExport saft, VatReturns vatReturns, IdentityConfirmation confirmation) {
        this.confirmation = confirmation;
        this.vatReturns = vatReturns;
        this.saft = saft;
        this.reports = reports;
    }

    @GetMapping("/accounts")
    List<Reports.Account> accounts() {
        return reports.accounts();
    }

    @GetMapping("/trial-balance")
    Reports.TrialBalance trialBalance(@RequestParam(required = false) Integer year) {
        return reports.trialBalance(year(year));
    }

    @GetMapping("/summary")
    Reports.Summary summary(@RequestParam(required = false) Integer year) {
        return reports.summary(year(year));
    }

    @GetMapping("/vat")
    Reports.VatReport vat(@RequestParam(required = false) Integer year) {
        return reports.vat(year(year));
    }

    @GetMapping("/vat-returns")
    VatReturns.Overview vatReturns(@RequestParam(required = false) Integer year) {
        return vatReturns.overview(year(year));
    }

    @GetMapping("/vat-returns/{year}/{term}")
    VatReturns.Detail vatReturn(@PathVariable int year, @PathVariable int term) {
        return vatReturns.detail(year(year), term(term));
    }

    @PutMapping("/vat-terms")
    void chooseVatTerms(@RequestBody VatReturns.TermsRequest body) {
        vatReturns.chooseTerms(body);
    }

    /** Brukeren har levert selv hos Skatteetaten. Appen sender ingenting. */
    @PostMapping("/vat-returns/{year}/{term}/delivered")
    VatReturns.Detail markDelivered(@PathVariable int year, @PathVariable int term, @RequestBody VatReturns.DeliverRequest body) {
        return vatReturns.deliver(year(year), term(term), body);
    }

    /** Brukeren har betalt i nettbanken eller fått pengene. Appen betaler ingenting. */
    @PostMapping("/vat-returns/{year}/{term}/paid")
    VatReturns.Detail markVatPaid(@PathVariable int year, @PathVariable int term, @RequestBody VatReturns.PaidRequest body) {
        return vatReturns.markPaid(year(year), term(term), body);
    }

    @PostMapping("/vat-returns/{year}/{term}/paid/undo")
    VatReturns.Detail undoVatPaid(@PathVariable int year, @PathVariable int term) {
        return vatReturns.undoPaid(year(year), term(term));
    }

    @GetMapping("/journal")
    List<Reports.Entry> journal(@RequestParam(required = false) Integer year, @RequestParam(required = false) String account) {
        if (account != null && !account.matches("[0-9]{4}")) {
            throw ApiProblem.invalid("INVALID_ACCOUNT", "Kontonummer har fire sifre.");
        }
        return reports.journal(year(year), account);
    }

    @GetMapping("/journal.csv")
    ResponseEntity<String> journalCsv(@RequestParam(required = false) Integer year) {
        confirmation.require();
        int y = year(year);
        return ResponseEntity.ok()
            .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"hovedbok-" + y + ".csv\"")
            .body("﻿" + reports.journalCsv(y));
    }

    /** Hele regnskapsåret i Skatteetatens standardformat (SAF-T Regnskap) */
    @GetMapping("/saft.xml")
    ResponseEntity<byte[]> saft(@RequestParam(required = false) Integer year) {
        confirmation.require();
        var file = saft.export(year(year));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_XML)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.name() + "\"")
            .body(file.content());
    }

    private static int term(int term) {
        if (term < VatReturns.WHOLE_YEAR || term > 6) {
            throw ApiProblem.invalid("INVALID_TERM", "Terminen er et tall fra 1 til 6, eller 0 for hele året.");
        }
        return term;
    }

    private static int year(Integer year) {
        int y = year == null ? Year.now().getValue() : year;
        if (y < 2000 || y > 2100) {
            throw ApiProblem.invalid("INVALID_YEAR", "Ugyldig år.");
        }
        return y;
    }
}
