-- Skatteetaten krever en merknad når et beløp i MVA-meldingen er negativt. Den låses sammen med resten av linjen.
-- Meldinger levert før dette har ingen merknad her, så kolonnen kan være tom.
ALTER TABLE vat_return_lines ADD COLUMN remark text
    CHECK (remark IN ('CREDIT_NOTE', 'ACCRUAL', 'WRONG_CODE', 'SOFTWARE_ERROR', 'IRREGULAR_INVOICING'));
ALTER TABLE vat_return_lines ADD CONSTRAINT vat_return_lines_remark_negative CHECK (remark IS NULL OR base < 0 OR vat < 0);
