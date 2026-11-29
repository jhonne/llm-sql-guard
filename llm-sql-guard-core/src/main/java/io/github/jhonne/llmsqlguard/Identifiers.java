package io.github.jhonne.llmsqlguard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** PostgreSQL identifier rules: unquoted names fold to lower case, quoted names keep their case. */
final class Identifiers {

    private Identifiers() {
    }

    static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        return s.toLowerCase(Locale.ROOT);
    }

    /** Splits {@code schema.table} on dots that are not inside double quotes, then normalizes each part. */
    static List<String> splitQualified(String raw) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (char c : raw.trim().toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            }
            if (c == '.' && !quoted) {
                parts.add(normalize(current.toString()));
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(normalize(current.toString()));
        return parts;
    }

    /** Normalizes a configured table name to {@code schema.table}. */
    static String tableKey(String configured, String defaultSchema) {
        List<String> parts = splitQualified(configured);
        return switch (parts.size()) {
            case 1 -> defaultSchema + "." + parts.get(0);
            case 2 -> parts.get(0) + "." + parts.get(1);
            default -> throw new IllegalArgumentException("Table name must be 'table' or 'schema.table': " + configured);
        };
    }
}
