-- Fakturaer i utenlandsk valuta. Regnskapet føres i kroner; beløpet på fakturaen og kursen lagres som dokumentasjon.
-- Kursene er åpne tall fra Norges Bank og gjelder alle foretak.
CREATE TABLE exchange_rates (
    currency text NOT NULL CHECK (currency IN ('USD', 'EUR', 'SEK', 'DKK', 'GBP', 'CHF')),
    rate_date date NOT NULL,
    -- Kroner for én enhet
    rate numeric(18,8) NOT NULL CHECK (rate > 0),
    PRIMARY KEY (currency, rate_date)
);
GRANT SELECT, INSERT ON exchange_rates TO regnskap_app;

ALTER TABLE vouchers
    ADD COLUMN currency text CHECK (currency IN ('USD', 'EUR', 'SEK', 'DKK', 'GBP', 'CHF')),
    ADD COLUMN foreign_total numeric(14,2) CHECK (foreign_total > 0),
    -- Satt når kronebeløpet er regnet ut med en kurs fra Norges Bank. Tomt når brukeren har skrevet beløpet selv.
    ADD COLUMN exchange_rate numeric(18,8),
    ADD COLUMN exchange_date date,
    -- Et utkast kan ha valuta uten beløp, men ikke et bokført bilag
    ADD CONSTRAINT vouchers_foreign_total CHECK ((foreign_total IS NULL OR currency IS NOT NULL) AND (journal_id IS NULL OR currency IS NULL OR foreign_total IS NOT NULL)),
    ADD CONSTRAINT vouchers_exchange CHECK ((exchange_rate IS NULL) = (exchange_date IS NULL) AND (exchange_rate IS NULL OR currency IS NOT NULL));

INSERT INTO accounts (number, name, type) VALUES
    ('8060', 'Valutagevinst', 'INCOME'),
    ('8160', 'Valutatap', 'EXPENSE');

INSERT INTO feature_flags (key, description, state) VALUES ('valuta', 'Bilag i utenlandsk valuta med kurs fra Norges Bank', 'ALL');
