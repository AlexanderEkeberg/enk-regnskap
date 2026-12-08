package no.aeregnskap.platform.web;

import org.springframework.http.HttpStatus;

/**
 * En forventet feil som vises for brukeren: fast kode (for frontend og tester) og en norsk melding.
 * Gir svaret {@code {"code": ..., "message": ...}} med riktig HTTP-status.
 */
public class ApiProblem extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ApiProblem(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiProblem notFound(String what) {
        return new ApiProblem(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " finnes ikke.");
    }

    public static ApiProblem invalid(String code, String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, code, message);
    }

    public static ApiProblem conflict(String code, String message) {
        return new ApiProblem(HttpStatus.CONFLICT, code, message);
    }

    public static ApiProblem featureOff() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "FEATURE_UNAVAILABLE", "Funksjonen er ikke tilgjengelig.");
    }
}
