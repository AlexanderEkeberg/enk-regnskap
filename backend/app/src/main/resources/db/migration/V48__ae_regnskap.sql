-- Systemet heter nå AE Regnskap. V1 kan ikke endres, så navnet på databasen rettes her.
COMMENT ON DATABASE regnskap IS 'AE Regnskap';

-- Lagrede innlogginger inneholder klassenavn fra før navnebyttet og kan ikke leses lenger. Alle må logge inn på nytt.
DELETE FROM spring_session;
