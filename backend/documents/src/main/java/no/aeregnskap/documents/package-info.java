/**
 * Filer (fase C1): logo, brevark og bilag. Lagres i databasen med RLS og kan aldri endres eller slettes.
 * Andre moduler bruker {@link Documents}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "documents")
package no.aeregnskap.documents;
