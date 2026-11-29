package io.github.jhonne.llmsqlguard;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Outcome of {@link SqlGuard#check}. Either {@link Accepted} or {@link Rejected}. */
public sealed interface GuardResult permits GuardResult.Accepted, GuardResult.Rejected {

    default boolean isAccepted() {
        return this instanceof Accepted;
    }

    /**
     * The query passed every check.
     *
     * @param sql        SQL re-rendered from the validated (and possibly rewritten) syntax tree.
     *                   Comments from the input are gone. Run this, never the original text.
     * @param parameters values for the {@code ?} placeholders in {@code sql}, in order
     * @param tables     real tables the query reads, normalized as {@code schema.table}
     */
    record Accepted(String sql, List<Object> parameters, Set<String> tables) implements GuardResult {
        public Accepted {
            Objects.requireNonNull(sql, "sql");
            parameters = List.copyOf(parameters);
            tables = Set.copyOf(tables);
        }
    }

    /**
     * The query was refused.
     *
     * @param code    machine-readable reason
     * @param message short human-readable explanation; it never echoes the full SQL text
     */
    record Rejected(RejectionCode code, String message) implements GuardResult {
        public Rejected {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(message, "message");
        }
    }
}
