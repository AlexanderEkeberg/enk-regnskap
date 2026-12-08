-- Betalingsinformasjon og kontaktperson på fakturaen, som på vanlige norske fakturaer.
-- SWIFT (BIC) for betaling fra utlandet; IBAN regnes ut fra kontonummeret. «Vår referanse» er selgerens kontaktperson.
ALTER TABLE company_invoice_settings
    ADD COLUMN swift text CHECK (swift ~ '^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$'),
    ADD COLUMN our_reference text CHECK (length(our_reference) BETWEEN 1 AND 100);

-- Kopieres til fakturaen ved utstedelse, som resten av selgeropplysningene
ALTER TABLE invoices
    ADD COLUMN seller_swift text,
    ADD COLUMN seller_our_reference text;

-- Rabatt i prosent per linje. Nettobeløpet er antall × pris × (1 − rabatt/100), avrundet til øre.
-- Kreditnotalinjer arver rabatten fra linjen de krediterer.
ALTER TABLE invoice_lines
    ADD COLUMN discount_percent numeric(5,2) NOT NULL DEFAULT 0 CHECK (discount_percent >= 0 AND discount_percent < 100);
