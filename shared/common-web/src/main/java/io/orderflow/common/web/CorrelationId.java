package io.orderflow.common.web;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public final class CorrelationId {
    public static final String HEADER = "Correlation-ID";
    public static final String KEY = "correlationId";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private CorrelationId() {
    }

    static String resolve(List<String> values) {
        if (values != null && values.size() == 1 && VALID.matcher(values.getFirst()).matches()) {
            return values.getFirst();
        }
        return UUID.randomUUID().toString();
    }
}
