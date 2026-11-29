package io.github.jhonne.llmsqlguard;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Matches function names against the blocked list. Entries ending in {@code *} are prefixes. */
final class FunctionMatcher {

    private final Set<String> exact = new HashSet<>();
    private final List<String> prefixes;
    private final Pattern textPattern;

    FunctionMatcher(Set<String> entries) {
        List<String> prefixList = new java.util.ArrayList<>();
        StringBuilder regex = new StringBuilder();
        for (String entry : entries) {
            String name = Identifiers.normalize(entry);
            String alternative;
            if (name.endsWith("*")) {
                String prefix = name.substring(0, name.length() - 1);
                prefixList.add(prefix);
                alternative = Pattern.quote(prefix) + "\\w*";
            } else {
                exact.add(name);
                alternative = Pattern.quote(name);
            }
            regex.append(regex.isEmpty() ? "" : "|").append(alternative);
        }
        this.prefixes = List.copyOf(prefixList);
        // name, optionally quoted, followed by an opening parenthesis
        this.textPattern = regex.isEmpty() ? null
                : Pattern.compile("(?i)(?<![\\w$])\"?(" + regex + ")\"?\\s*\\(");
    }

    boolean isBlocked(String rawName) {
        if (rawName == null) {
            return false;
        }
        String name = Identifiers.normalize(rawName);
        return exact.contains(name) || prefixes.stream().anyMatch(name::startsWith);
    }

    /**
     * Last-resort text scan of the rendered SQL, with string literals removed. It exists in case a
     * function sits in a corner of the tree that neither traversal visits. A false positive here only
     * rejects a query; it never lets one through.
     */
    String findInText(String sql) {
        if (textPattern == null) {
            return null;
        }
        String withoutLiterals = sql.replaceAll("'(?:[^']|'')*'", "''");
        var m = textPattern.matcher(withoutLiterals);
        return m.find() ? m.group(1) : null;
    }
}
