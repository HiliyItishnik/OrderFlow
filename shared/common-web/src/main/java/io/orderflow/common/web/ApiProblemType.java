package io.orderflow.common.web;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.util.Assert;

/**
 * Stable error metadata shared by all occurrences of one problem type.
 * Services define their own constants and supply only client-safe details.
 */
public record ApiProblemType(String code, HttpStatus status, String title) {
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9]*(_[A-Z0-9]+)*");

    public ApiProblemType {
        Assert.isTrue(code != null && CODE.matcher(code).matches(), "Expected an UPPER_SNAKE_CASE code");
        Assert.isTrue(status != null && status.isError(), "Expected a 4xx or 5xx status");
        Assert.hasText(title, "Problem title is required");
    }

    /** Creates a fresh response body, preserving the encoded path without query or fragment. */
    public ProblemDetail create(String detail, URI requestUri) {
        Assert.hasText(detail, "Problem detail is required");
        Assert.notNull(requestUri, "Request URI is required");
        String path = requestUri.getRawPath();
        Assert.isTrue(path != null && path.startsWith("/") && !path.startsWith("//"),
                "Expected an absolute request path");

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("/problems/" + code.toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setTitle(title);
        problem.setInstance(URI.create(path));
        problem.setProperty("code", code);
        return problem;
    }
}
