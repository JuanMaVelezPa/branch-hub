package dev.jotaeme.branchhub.application.security.model;

/**
 * An accepted renewal: the new tokens, and whether it was a first use or a reuse within the margin.
 */
public record RefreshResult(AuthResult tokens, RefreshRenewal.Reason reason) {
}
