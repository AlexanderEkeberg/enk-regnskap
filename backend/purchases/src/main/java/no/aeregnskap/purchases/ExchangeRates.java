package no.aeregnskap.purchases;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * Valutakurser fra Norges Banks åpne tjeneste. Bare valuta og datoer sendes ut, aldri beløp eller noe om foretaket.
 * Kursen er et forslag; brukeren kontrollerer kronebeløpet.
 */
@Component
class ExchangeRates {

    static final Set<String> CURRENCIES = Set.of("USD", "EUR", "SEK", "DKK", "GBP", "CHF");
    private static final String URL = "https://data.norges-bank.no/api/data/EXR/B.%s.NOK.SP?format=csv&locale=en&startPeriod=%s&endPeriod=%s";
    /** Det er ingen kurser i helger og på helligdager. Da gjelder den siste før datoen. Påsken er lengst. */
    private static final int DAYS_BACK = 10;
    private static final Logger log = LoggerFactory.getLogger(ExchangeRates.class);

    /** @param rate kroner for én enhet */
    record Rate(String currency, LocalDate date, BigDecimal rate) {
        BigDecimal kroner(BigDecimal amount) {
            return amount.multiply(rate).setScale(2, RoundingMode.HALF_UP);
        }
    }

    private record Key(String currency, LocalDate day) { }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    /** Svar for dager uten egen kurs, så samme helg ikke slås opp hver gang */
    private final Cache<Key, Rate> recent = Caffeine.newBuilder().maximumSize(1_000).expireAfterWrite(Duration.ofMinutes(30)).build();

    ExchangeRates(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Siste kurs på eller før dagen. Kalles utenfor en transaksjon, fordi den kan spørre Norges Bank. */
    Optional<Rate> find(String currency, LocalDate wanted) {
        LocalDate today = LocalDate.now(clock);
        LocalDate day = wanted.isAfter(today) ? today : wanted;
        var stored = stored(currency, day);
        if (!stored.isEmpty() && stored.getFirst().date().equals(day)) {
            return Optional.of(stored.getFirst());
        }
        var key = new Key(currency, day);
        var known = recent.getIfPresent(key);
        if (known != null) {
            return Optional.of(known);
        }
        var fetched = fetch(currency, day);
        for (var rate : fetched) {
            jdbc.sql("INSERT INTO exchange_rates (currency, rate_date, rate) VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(rate.currency(), rate.date(), rate.rate()).update();
        }
        if (fetched.isEmpty()) {
            return Optional.empty(); // en eldre lagret kurs kan være feil dag, så brukeren skriver beløpet selv
        }
        var latest = stored(currency, day).stream().findFirst();
        latest.ifPresent(rate -> recent.put(key, rate));
        return latest;
    }

    /** Kursen som gir akkurat dette kronebeløpet, når brukeren har brukt forslaget. Spør aldri Norges Bank. */
    Optional<Rate> matching(String currency, LocalDate day, BigDecimal amount, BigDecimal kroner) {
        return stored(currency, day).stream().filter(rate -> rate.kroner(amount).compareTo(kroner) == 0).findFirst();
    }

    private List<Rate> stored(String currency, LocalDate day) {
        return jdbc.sql("SELECT currency, rate_date, rate FROM exchange_rates WHERE currency = ? AND rate_date BETWEEN ? AND ? ORDER BY rate_date DESC")
            .params(currency, day.minusDays(DAYS_BACK), day)
            .query((rs, n) -> new Rate(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getBigDecimal(3))).list();
    }

    private List<Rate> fetch(String currency, LocalDate day) {
        try {
            var request = HttpRequest.newBuilder(URI.create(URL.formatted(currency, day.minusDays(DAYS_BACK), day)))
                .timeout(Duration.ofSeconds(5)).header("User-Agent", "regnskap-valutakurs").GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return parse(response.body(), currency).stream().filter(r -> !r.date().isAfter(day) && r.date().isAfter(day.minusDays(DAYS_BACK + 1))).toList();
            }
            log.warn("Norges Bank svarte {} på spørsmål om valutakurs", response.statusCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalArgumentException | java.time.DateTimeException e) {
            log.warn("Valutakursen kunne ikke hentes ({})", e.getClass().getSimpleName());
        }
        return List.of();
    }

    /** Svenske og danske kroner og sveitsiske franc oppgis per 100. UNIT_MULT sier hvor mange nuller som må bort. */
    static List<Rate> parse(String csv, String currency) {
        var rows = csv.replace("\uFEFF", "").lines().map(line -> line.split(";")).toList();
        if (rows.isEmpty()) {
            return List.of();
        }
        var header = Arrays.asList(rows.getFirst());
        int base = header.indexOf("BASE_CUR");
        int quote = header.indexOf("QUOTE_CUR");
        int unit = header.indexOf("UNIT_MULT");
        int date = header.indexOf("TIME_PERIOD");
        int value = header.indexOf("OBS_VALUE");
        if (base < 0 || quote < 0 || unit < 0 || date < 0 || value < 0) {
            throw new IllegalArgumentException("Ukjent format fra Norges Bank");
        }
        var result = new ArrayList<Rate>();
        for (var row : rows.subList(1, rows.size())) {
            if (row.length != header.size() || !currency.equals(row[base]) || !"NOK".equals(row[quote])) {
                continue;
            }
            var rate = new BigDecimal(row[value]).movePointLeft(Integer.parseInt(row[unit]));
            if (rate.signum() > 0) {
                result.add(new Rate(currency, LocalDate.parse(row[date]), rate));
            }
        }
        return result;
    }
}
