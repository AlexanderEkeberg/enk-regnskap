package no.aeregnskap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Starter hele appen. Alle forretningsmoduler ligger i egne Maven-moduler under
 * {@code no.aeregnskap.*} og settes sammen her til én jar.
 */
@SpringBootApplication
public class RegnskapApplication {

    public static void main(String[] args) {
        SpringApplication.run(RegnskapApplication.class, args);
    }
}
