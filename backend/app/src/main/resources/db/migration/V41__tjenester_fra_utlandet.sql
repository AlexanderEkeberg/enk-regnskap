-- Tjenester kjøpt fra utlandet (MVA-kode 86). Fakturaen har ingen MVA. Kjøperen beregner 25 % selv og trekker den fra igjen.
INSERT INTO accounts (number, name, type) VALUES
    ('2704', 'Utgående merverdiavgift, tjenester fra utlandet', 'LIABILITY'),
    ('2714', 'Inngående merverdiavgift, tjenester fra utlandet', 'ASSET');

ALTER TABLE journal_lines DROP CONSTRAINT journal_lines_vat_code_check;
ALTER TABLE journal_lines ADD CONSTRAINT journal_lines_vat_code_check
    CHECK (vat_code IN ('3', '31', '33', '5', '6', '1', '11', '13', '86'));

ALTER TABLE vat_return_lines DROP CONSTRAINT vat_return_lines_vat_code_check;
ALTER TABLE vat_return_lines ADD CONSTRAINT vat_return_lines_vat_code_check
    CHECK (vat_code IN ('3', '31', '33', '5', '6', '1', '11', '13', '86'));

-- MVA-en står ikke på bilaget, så satsen og beløpet på linjen er 0. Den beregnes når bilaget bokføres.
ALTER TABLE voucher_lines ADD COLUMN foreign_service boolean NOT NULL DEFAULT false;
ALTER TABLE voucher_lines ADD CONSTRAINT voucher_lines_foreign_service_check
    CHECK (NOT foreign_service OR (vat_rate = 0 AND vat_amount = 0));

INSERT INTO feature_flags (key, description, state) VALUES ('utlandskjop', 'Bilag: tjenester kjøpt fra utlandet (MVA-kode 86)', 'ALL');
