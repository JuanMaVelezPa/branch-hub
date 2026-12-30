package dev.jotaeme.branchhub.application.security.exception;

import dev.jotaeme.branchhub.application.common.exception.UnauthorizedException;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;

/**
 * A renewal that ends in a 401. The reason is for metrics only: the client never sees it.
 */
public class RefreshRejectedException extends UnauthorizedException {
    private final Reason reason;

    public RefreshRejectedException(String message, Reason reason) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
