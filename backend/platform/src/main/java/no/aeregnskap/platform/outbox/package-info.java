/**
 * Transactional outbox. Andre moduler skriver hendelser med {@link Outbox#publish} i samme
 * transaksjon som endringen, og lager en {@link OutboxHandler} per hendelsestype som leverer dem.
 */
@org.springframework.modulith.NamedInterface("outbox")
package no.aeregnskap.platform.outbox;
