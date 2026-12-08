package no.aeregnskap.platform.observability;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
class UnexpectedErrorAdvice extends ResponseEntityExceptionHandler {

    private final ErrorEvents errors;

    UnexpectedErrorAdvice(ErrorEvents errors) {
        this.errors = errors;
    }

    record ErrorBody(String code, String message, String errorId) {
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ErrorBody> unexpected(RuntimeException exception) {
        String id = errors.record(ErrorEvents.Source.WEB, exception);
        return ResponseEntity.internalServerError().body(new ErrorBody(
            "UNEXPECTED_ERROR", "Noe gikk galt. Prøv igjen eller oppgi feilkoden til driftsansvarlig.", id));
    }
}
