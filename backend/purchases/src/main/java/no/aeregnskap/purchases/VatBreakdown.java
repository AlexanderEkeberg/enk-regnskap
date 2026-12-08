package no.aeregnskap.purchases;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finner MVA-en på fakturaen ved å regne: grunnlag + MVA må bli totalen på øret, og MVA-en må stemme med satsen.
 * Går ikke regnestykket opp på nøyaktig én måte, foreslås ingen MVA.
 */
final class VatBreakdown {

    private record Part(int rate, BigDecimal net, BigDecimal vat) {
        BigDecimal gross() {
            return net.add(vat);
        }
    }

    private static final Pattern RATE = Pattern.compile("(?<![\\d,.])(25|15|12)(?:[,.]0{1,2})?[ \\t]?%");
    private static final Pattern ZERO = Pattern.compile("(?<![\\d,.])0(?:[,.]0{1,2})?[ \\t]?%");
    private static final Pattern VAT = Pattern.compile("(?iu)\\b(?:mva|merverdiavgift|moms|vat)\\b");
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\d,.−-])" + TextVoucherReader.MONEY + "(?![\\d%]|[ \\t]?%)");
    private static final int MAX_PARTS = 40;

    private VatBreakdown() { }

    static List<VoucherSuggestion.Row> find(List<String> lines, BigDecimal total) {
        var parts = new ArrayList<List<Part>>(List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>()));
        var rates = List.of(25, 15, 12);
        var exempt = new ArrayList<Part>();
        for (String line : lines) {
            if (line.length() > 500) continue;
            var found = new LinkedHashSet<Integer>();
            var r = RATE.matcher(line);
            while (r.find()) found.add(Integer.valueOf(r.group(1)));
            boolean vat = VAT.matcher(line).find();
            if (found.size() > 1 || (found.isEmpty() && !vat && !ZERO.matcher(line).find())) continue;
            var amounts = amounts(line);
            if (found.isEmpty() && !vat) {
                amounts.forEach(n -> add(exempt, new Part(0, n, BigDecimal.ZERO.setScale(2))));
                continue;
            }
            for (int rate : found.isEmpty() ? rates : List.copyOf(found)) {
                var list = parts.get(rates.indexOf(rate));
                for (var v : amounts) {
                    // MVA-beløpet alene, når hele fakturaen har samme sats
                    if (vat && near(v, total.multiply(BigDecimal.valueOf(rate)).divide(BigDecimal.valueOf(100 + rate), 4, RoundingMode.HALF_UP))) {
                        add(list, new Part(rate, total.subtract(v), v));
                    }
                    for (var net : amounts) {
                        if (!found.isEmpty() && near(v, net.multiply(BigDecimal.valueOf(rate)).movePointLeft(2))) add(list, new Part(rate, net, v));
                    }
                }
            }
        }
        var solutions = solve(parts, List.of(), total);
        if (solutions.isEmpty()) solutions = solve(parts, exempt, total);
        if (solutions.size() != 1) return List.of();
        return solutions.iterator().next().stream()
            .map(p -> new VoucherSuggestion.Row(null, p.net(), p.gross(), p.rate(), p.vat())).toList();
    }

    /** Høyst én del per sats. Minst én del må ha MVA. */
    private static Set<List<Part>> solve(List<List<Part>> parts, List<Part> exempt, BigDecimal total) {
        var solutions = new LinkedHashSet<List<Part>>();
        for (var a : withNone(parts.get(0))) {
            for (var b : withNone(parts.get(1))) {
                for (var c : withNone(parts.get(2))) {
                    var chosen = new ArrayList<Part>();
                    if (a != null) chosen.add(a);
                    if (b != null) chosen.add(b);
                    if (c != null) chosen.add(c);
                    if (chosen.isEmpty()) continue;
                    var left = total.subtract(chosen.stream().map(Part::gross).reduce(BigDecimal.ZERO, BigDecimal::add));
                    if (exempt.isEmpty()) {
                        if (left.signum() == 0) solutions.add(chosen);
                    } else if (left.signum() > 0) {
                        exempt.stream().filter(e -> e.net().compareTo(left) == 0).findFirst().ifPresent(e -> {
                            chosen.add(e);
                            solutions.add(chosen);
                        });
                    }
                    if (solutions.size() > 1) return solutions;
                }
            }
        }
        return solutions;
    }

    private static List<Part> withNone(List<Part> parts) {
        var list = new ArrayList<Part>(parts);
        list.add(null);
        return list;
    }

    private static void add(List<Part> list, Part part) {
        if (list.size() < MAX_PARTS && part.net().signum() > 0 && !list.contains(part)) list.add(part);
    }

    /** Høyst to øre avvik, for fakturaer som runder av MVA-en per linje */
    private static boolean near(BigDecimal value, BigDecimal expected) {
        return value.subtract(expected).abs().compareTo(new BigDecimal("0.02")) <= 0;
    }

    static List<BigDecimal> amounts(String line) {
        var result = new ArrayList<BigDecimal>();
        var m = AMOUNT.matcher(line);
        while (m.find() && result.size() < 12) {
            String amount = TextVoucherReader.money(m.group(1));
            if (amount != null) result.add(new BigDecimal(amount).setScale(2, RoundingMode.HALF_UP));
        }
        return result;
    }
}
