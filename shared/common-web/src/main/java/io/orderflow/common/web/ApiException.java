package io.orderflow.common.web;

import java.util.Objects;

import org.springframework.util.Assert;

/** An expected failure whose detail is safe to show to the caller. */
public final class ApiException extends RuntimeException {
    private final ApiProblemType type;

    public ApiException(ApiProblemType type, String publicDetail) {
        super(publicDetail);
        Assert.hasText(publicDetail, "Public detail is required");
        this.type = Objects.requireNonNull(type, "Problem type is required");
    }

    public ApiProblemType getType() {
        return type;
    }
}
