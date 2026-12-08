package no.aeregnskap.operations;

import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
class OperationsDatabase {

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final boolean configured;

    OperationsDatabase(@Value("${spring.datasource.url}") String url,
                       @Value("${regnskap.operations.database-password:}") String password) {
        var source = new DriverManagerDataSource(url, "regnskap_operations", password);
        this.jdbc = JdbcClient.create(source);
        this.transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        this.configured = !password.isEmpty();
    }

    <T> T execute(Function<JdbcClient, T> work) {
        if (!configured) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Databasetilgang for drift er ikke konfigurert.");
        }
        return transaction.execute(status -> work.apply(jdbc));
    }
}
