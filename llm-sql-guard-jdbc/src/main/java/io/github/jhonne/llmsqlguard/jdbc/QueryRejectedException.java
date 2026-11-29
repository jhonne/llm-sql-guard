package io.github.jhonne.llmsqlguard.jdbc;

import io.github.jhonne.llmsqlguard.GuardResult;
import io.github.jhonne.llmsqlguard.RejectionCode;

/** The validator refused the query. Nothing was sent to the database. */
public class QueryRejectedException extends RuntimeException {

    private final transient GuardResult.Rejected rejection;

    public QueryRejectedException(GuardResult.Rejected rejection) {
        super(rejection.code() + ": " + rejection.message());
        this.rejection = rejection;
    }

    public RejectionCode code() {
        return rejection.code();
    }

    public GuardResult.Rejected rejection() {
        return rejection;
    }
}
