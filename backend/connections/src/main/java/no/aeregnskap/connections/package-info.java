/**
 * Tilkoblinger: foretakets egen e-post. Henter fakturaer fra innboksen til bilagsinnboksen (IMAP) og sender
 * PDF-fakturaer fra foretakets adresse (SMTP). Andre moduler bruker {@link CompanyMail}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "connections")
package no.aeregnskap.connections;
