package no.aeregnskap.company;

import org.springframework.http.HttpStatus;

import no.aeregnskap.platform.web.ApiProblem;

/** Tilgang til foretaket nektes. Er et {@link ApiProblem}, så alle moduler svarer likt. */
class CompanyAccessException extends ApiProblem {

    final HttpStatus status;
    final String code;

    CompanyAccessException(HttpStatus status, String code, String message) {
        super(status, code, message);
        this.status = status;
        this.code = code;
    }
}
