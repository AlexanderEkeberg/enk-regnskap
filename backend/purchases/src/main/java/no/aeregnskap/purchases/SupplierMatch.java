package no.aeregnskap.purchases;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Kjenner igjen en av foretakets egne leverandører på org.nr., kontonummer, avsender eller navn. */
record SupplierMatch(List<Known> suppliers) {

    record Known(UUID id, String name, String org, String account, String email) { }

    /** Vanlige gratisdomener: her må avsenderen stemme helt, ikke bare domenet */
    private static final Set<String> SHARED_DOMAINS = Set.of("gmail.com", "googlemail.com", "outlook.com", "hotmail.com",
        "live.com", "live.no", "msn.com", "yahoo.com", "yahoo.no", "icloud.com", "me.com", "online.no", "zoho.eu",
        "zohomail.eu", "proton.me", "protonmail.com", "hotmail.no");

    Set<String> orgNumbers() {
        return suppliers.stream().map(Known::org).filter(java.util.Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }

    /** {@code null} når ingen passer, eller flere gjør det */
    UUID find(VoucherSuggestion read, String from) {
        String org = read.value("supplierOrg");
        if (org != null) {
            // Et tydelig org.nr. avgjør alene: en ny leverandør skal ikke føres på en annen
            return only(s -> org.equals(s.org()));
        }
        String account = read.value("bankAccount");
        UUID found = account == null ? null : only(s -> account.equals(s.account()));
        if (found == null && from != null) found = only(s -> sender(from, s.email()));
        String name = read.value("supplierName");
        return found == null && name != null ? only(s -> name.strip().equalsIgnoreCase(s.name().strip())) : found;
    }

    boolean knowsSender(String from) {
        return from != null && suppliers.stream().anyMatch(s -> sender(from, s.email()));
    }

    private UUID only(Predicate<Known> test) {
        var hits = suppliers.stream().filter(test).limit(2).toList();
        return hits.size() == 1 ? hits.getFirst().id() : null;
    }

    /** Samme adresse, eller samme domene når domenet ikke er et gratisdomene */
    private static boolean sender(String from, String email) {
        if (email == null) return false;
        String known = email.strip().toLowerCase(Locale.ROOT);
        String domain = from.substring(from.indexOf('@') + 1);
        return known.equals(from) || (!SHARED_DOMAINS.contains(domain) && known.substring(known.indexOf('@') + 1).equals(domain));
    }
}
