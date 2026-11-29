package io.github.jhonne.llmsqlguard;

/** Why a query was rejected. Stable codes, safe to log and to return to callers. */
public enum RejectionCode {
    /** Input is null or blank. */
    EMPTY,
    /** Input is longer than the configured maximum. */
    TOO_LONG,
    /** The parser could not read the input as PostgreSQL. */
    PARSE_ERROR,
    /** More than one statement, for example {@code SELECT 1; DROP TABLE x}. */
    MULTIPLE_STATEMENTS,
    /** The statement is not a SELECT (INSERT, UPDATE, DELETE, DDL, SET, ...). */
    NOT_SELECT,
    /** {@code SELECT ... INTO} creates a table. */
    SELECT_INTO,
    /** {@code FOR UPDATE}, {@code FOR SHARE} and friends take row locks. */
    LOCKING_CLAUSE,
    /** A CTE whose body is INSERT, UPDATE or DELETE. */
    WRITABLE_CTE,
    /** A table (or view) that is not on the allowlist. */
    TABLE_NOT_ALLOWED,
    /** A column that is not on the column allowlist of its table. */
    COLUMN_NOT_ALLOWED,
    /** A function on the blocked list. */
    FUNCTION_NOT_ALLOWED,
    /** Bind parameters in the input ({@code ?}, {@code $1}, {@code :name}). Only the guard adds parameters. */
    PARAMETER_NOT_ALLOWED,
    /** The query touches a scoped table but no scope value was given. */
    SCOPE_VALUE_REQUIRED,
    /** A construct the guard does not know how to inspect. Rejected rather than guessed. */
    UNSUPPORTED_CONSTRUCT
}
