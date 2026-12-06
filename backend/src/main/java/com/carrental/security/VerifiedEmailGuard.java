package com.carrental.security;

/**
 * EV1 (26/11/2026): a self-registered USER must verify their email before booking, deposits or AI.
 * Modules call this shared contract; the auth module implements it from the account data, so booking,
 * payment and ai do not depend on auth directly. Throws {@code EmailNotVerifiedException} (403).
 */
public interface VerifiedEmailGuard {
    void requireVerifiedUser(Actor actor);
}
