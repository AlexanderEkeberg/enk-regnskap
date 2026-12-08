-- Frister-siden bruker nå ekte data (MVA, kundefakturaer og leverandørfakturaer) og er ikke lenger en skisse
UPDATE feature_flags SET description = 'Frister: MVA, fakturaer og kjøp som forfaller', state = 'ALL' WHERE key = 'frister';
