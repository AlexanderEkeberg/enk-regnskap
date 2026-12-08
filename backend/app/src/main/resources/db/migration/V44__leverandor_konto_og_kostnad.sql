-- Kontonummer vises når regningen skal betales i nettbanken. Vanlig kostnad foreslås på nye bilag.
ALTER TABLE suppliers
    ADD COLUMN bank_account text CHECK (bank_account ~ '^[0-9]{11}$'),
    ADD COLUMN cost_account text REFERENCES accounts (number);
