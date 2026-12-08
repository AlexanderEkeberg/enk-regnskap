-- Bilag som ikke skal bokføres (vedlegg som ikke er fakturaer, duplikater, private kjøp) kan avvises.
-- Bare utkast kan avvises (voucher_guard stopper endringer på bokførte bilag). Et avvist bilag slettes ikke:
-- originalen og revisjonssporet blir liggende, og bilaget kan hentes tilbake til gjennomgang.
ALTER TABLE vouchers
    ADD COLUMN rejected_at   timestamptz,
    ADD COLUMN reject_reason text CHECK (reject_reason IN ('NOT_INVOICE', 'DUPLICATE', 'PRIVATE', 'OTHER')),
    -- Grov vurdering av vedlegget når det kommer inn: «NOT_INVOICE» for datablad, vilkår, logoer og lignende
    ADD COLUMN hint          text CHECK (hint IN ('NOT_INVOICE')),
    ADD COLUMN hint_checked  boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT vouchers_reject_draft CHECK (rejected_at IS NULL OR journal_id IS NULL),
    ADD CONSTRAINT vouchers_reject_reason CHECK ((rejected_at IS NULL) = (reject_reason IS NULL));
