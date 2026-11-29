package io.github.jhonne.llmsqlguard;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * Things the guard gets wrong today. Each test states the behaviour we want and is disabled with the
 * reason. All of them fail closed: a legitimate query is rejected, nothing unsafe is let through.
 */
class KnownLimitationsTest {

    private final SqlGuard guard = TestGuards.standard();

    @Test
    @Disabled("JSqlParser 5.4 cannot parse PostgreSQL escape strings with a backslash-escaped quote (E'a\\'b'). "
            + "The guard returns PARSE_ERROR. Workaround: standard strings with doubled quotes ('a''b').")
    void escapeStringWithBackslashQuote() {
        assertThat(guard.check("SELECT name FROM products WHERE name = E'O\\'Brien'").isAccepted()).isTrue();
    }

    @Test
    void escapeStringWithBackslashQuoteIsRejectedToday() {
        GuardResult result = guard.check("SELECT name FROM products WHERE name = E'O\\'Brien'");

        assertThat(((GuardResult.Rejected) result).code()).isEqualTo(RejectionCode.PARSE_ERROR);
    }

    @Test
    @Disabled("The TABLE shorthand (TABLE orders) is parsed as TableStatement, which the walker does not handle yet. "
            + "It is rejected as UNSUPPORTED_CONSTRUCT instead of being rewritten like SELECT * FROM orders.")
    void tableShorthandIsRewritten() {
        GuardResult result = guard.check("TABLE products");

        assertThat(result.isAccepted()).isTrue();
    }
}
