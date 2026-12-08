/**
 * Fakturaer (fase B4): utkast, utstedelse med nummer uten hull og automatisk bokføring.
 * Utstedte fakturaer er låst i databasen; korrigering skjer med kreditnota (B5).
 */
@org.springframework.modulith.ApplicationModule(displayName = "invoicing")
package no.aeregnskap.invoicing;
