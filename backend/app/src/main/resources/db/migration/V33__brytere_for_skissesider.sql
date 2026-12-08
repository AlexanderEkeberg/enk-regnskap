-- Sider som ennå bare har eksempeldata får hver sin bryter, så drift kan vise dem når de trengs.
-- Alle starter som AV. DEMO_PAGES må i tillegg være på, så eksempeldata aldri vises i produksjon.
INSERT INTO feature_flags (key, description, state) VALUES
    ('faste-fakturaer', 'Faste fakturaer (skisse med eksempeltall)', 'OFF'),
    ('frister', 'Frister og varsler (skisse med eksempeltall)', 'OFF'),
    ('timer', 'Timer og kalender (skisse med eksempeltall)', 'OFF'),
    ('kjoring', 'Kjøring (skisse med eksempeltall)', 'OFF'),
    ('arsoppgjor', 'Årsoppgjør (skisse med eksempeltall)', 'OFF'),
    ('varselinnstillinger', 'Innstillinger → Varsler (skisse med eksempeltall)', 'OFF');
