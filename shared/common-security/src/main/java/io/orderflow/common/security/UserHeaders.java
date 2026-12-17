package io.orderflow.common.security;

/** Internal request headers set by the gateway after access token verification. */
public final class UserHeaders {
    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLES = "X-User-Roles";

    private UserHeaders() {
    }
}
