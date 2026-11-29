package io.github.jhonne.llmsqlguard;

/** Internal control flow: thrown deep in the tree walk, turned into {@link GuardResult.Rejected} at the top. */
final class Rejection extends RuntimeException {

    final RejectionCode code;

    Rejection(RejectionCode code, String message) {
        super(message, null, false, false);
        this.code = code;
    }
}
