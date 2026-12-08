/**
 * Registrering, innlogging (passkey, passord + TOTP), økter, gjenoppretting, frekvensbegrensning og
 * sikkerhetsoppsett. Andre moduler bruker bare {@link no.aeregnskap.identity.CurrentUsers}.
 */
@org.springframework.modulith.ApplicationModule(displayName = "identity-access")
package no.aeregnskap.identity;
