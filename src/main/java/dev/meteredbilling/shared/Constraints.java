package dev.meteredbilling.shared;

import java.util.Optional;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/**
 * Reads the name of the constraint PostgreSQL reported as violated. Unique, exclusion and
 * check constraints report their own name; the invariant triggers in the migrations raise
 * with {@code USING CONSTRAINT = '<name>'}, so every database-enforced rule is identified the
 * same way.
 */
public final class Constraints {

    private Constraints() {
    }

    public static Optional<String> violated(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof PSQLException psql) {
                ServerErrorMessage message = psql.getServerErrorMessage();
                return Optional.ofNullable(message == null ? null : message.getConstraint());
            }
        }
        return Optional.empty();
    }

    public static boolean isViolationOf(Throwable failure, String constraint) {
        return violated(failure).filter(constraint::equals).isPresent();
    }
}
