package io.github.jhonne.llmsqlguard;

/**
 * Something that decides whether a piece of SQL may run, and how. {@link SqlGuard} is the
 * implementation shipped with the library; the interface exists so the executor can be tested
 * (and so the database-side barriers can be proven) with a validator that lets anything through.
 */
@FunctionalInterface
public interface SqlValidator {

    /**
     * @param sql        untrusted SQL, typically produced by an LLM
     * @param scopeValue value for the mandatory scope filter (tenant id, user id...), or null
     */
    GuardResult check(String sql, Object scopeValue);
}
