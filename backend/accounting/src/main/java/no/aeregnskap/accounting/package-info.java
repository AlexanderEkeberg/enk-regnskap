/**
 * Kontoplan og hovedbok (fase B3). Andre moduler bokfører med {@link Ledger#post}.
 * Bokførte poster endres aldri; databasen stopper både endring og poster som ikke går i null.
 */
@org.springframework.modulith.ApplicationModule(displayName = "accounting")
package no.aeregnskap.accounting;
