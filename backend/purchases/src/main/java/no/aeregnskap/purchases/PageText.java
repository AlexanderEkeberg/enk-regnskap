package no.aeregnskap.purchases;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Teksten i et bilag som biter med plassering på siden. Da finner vi «Forfallsdato» og ser til høyre eller rett under,
 * slik et menneske gjør. Tekst fra OCR har ingen plassering; da er hver linje én bit.
 */
record PageText(List<Cell> cells, List<String> lines) {

    record Cell(int page, int line, int y, int height, int from, int to, String text) {
        boolean below(Cell label) {
            return page == label.page && line > label.line && from <= label.to + 3 && to >= label.from - 3;
        }
    }

    private static final int MAX_CELLS = 6_000;
    private static final int MAX_CELL = 300;

    /** Fra {@code IsolatedPdf.Mode.LAYOUT} */
    static PageText fromLayout(String raw) {
        var cells = new ArrayList<Cell>();
        var lines = new ArrayList<String>();
        int last = -1;
        for (String row : raw.split("\n")) {
            String[] p = row.split("\t", 7);
            if (p.length < 7) continue;
            var cell = new Cell(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]),
                Integer.parseInt(p[4]), Integer.parseInt(p[5]), p[6]);
            if (cells.size() < MAX_CELLS && p[6].length() <= MAX_CELL) cells.add(cell);
            if (cell.line() == last) lines.set(lines.size() - 1, lines.getLast() + " " + p[6]);
            else lines.add(p[6]);
            last = cell.line();
        }
        return new PageText(List.copyOf(cells), List.copyOf(lines));
    }

    static PageText fromPlain(String raw) {
        return new PageText(List.of(), raw.replaceAll("[\\u00a0\\u202f\\p{Cntrl}&&[^\r\n\t]]", " ").lines().toList());
    }

    String plain() {
        return String.join("\n", lines);
    }

    /** Korte tekster øverst på første side, der dokumentet sier hva det er */
    List<String> headings() {
        var all = cells.isEmpty() ? lines.stream().limit(20) : cells.stream().filter(c -> c.page() == 1 && c.line() < 20).map(Cell::text);
        return all.map(String::strip).filter(t -> t.length() <= 60).toList();
    }

    /** Tekstene på samme linje som et org.nr., og rett over det i samme spalte */
    List<String> around(String org) {
        var found = new ArrayList<String>();
        for (var cell : cells) {
            if (!cell.text().replace(" ", "").contains(org)) continue;
            var row = cells.stream().filter(c -> c.line() == cell.line()).toList();
            row.forEach(c -> found.add(c.text()));
            // Ledeteksten «Org.nr.» står ofte som egen bit til venstre for nummeret
            int index = row.indexOf(cell);
            var label = index > 0 && row.get(index - 1).text().length() <= 25 ? row.get(index - 1) : cell;
            cells.stream().filter(c -> c.page() == cell.page() && c.line() < cell.line() && cell.y() - c.y() <= 5 * Math.max(cell.height(), 8)
                && Math.abs(c.from() - label.from()) <= 3).forEach(c -> found.add(c.text()));
        }
        return found;
    }

    /**
     * Verdiene som hører til en ledetekst: i samme bit, i neste bit til høyre, eller i den nærmeste biten under.
     * {@code clean} gir {@code null} for verdier som ikke er gyldige.
     */
    Set<String> near(Pattern label, Pattern value, Function<String, String> clean) {
        var found = new LinkedHashSet<String>();
        for (int i = 0; i < cells.size(); i++) {
            var cell = cells.get(i);
            var m = label.matcher(cell.text());
            if (!m.lookingAt()) continue;
            String rest = cell.text().substring(m.end()).replaceFirst("^[\\s:#.]+", "");
            if (!rest.isEmpty()) {
                // Ledeteksten må stå alene eller rett foran verdien
                add(found, rest, value, clean);
                continue;
            }
            var right = i + 1 < cells.size() && cells.get(i + 1).line() == cell.line() ? cells.get(i + 1) : null;
            // Et kolon alene kan stå som egen bit mellom ledeteksten og verdien
            if (right != null && right.text().equals(":")) {
                right = i + 2 < cells.size() && cells.get(i + 2).line() == cell.line() ? cells.get(i + 2) : null;
            }
            if (right != null && add(found, right.text(), value, clean)) continue;
            for (int j = i + 1; j < cells.size(); j++) {
                var under = cells.get(j);
                if (under.page() != cell.page() || under.y() - cell.y() > 3 * Math.max(cell.height(), 8)) break;
                if (under.below(cell)) {
                    add(found, under.text(), value, clean);
                    break;
                }
            }
        }
        return found;
    }

    private static boolean add(Set<String> found, String text, Pattern value, Function<String, String> clean) {
        var m = value.matcher(text.strip());
        if (!m.matches()) return false;
        String cleaned = clean.apply(m.group(1));
        if (cleaned == null) return false;
        found.add(cleaned);
        return true;
    }
}
