package io.orderflow.common.web;

import io.micrometer.context.ThreadLocalAccessor;
import org.slf4j.MDC;

/** Bridge only the correlation ID between Reactor Context and the current logging scope. */
public final class CorrelationIdAccessor implements ThreadLocalAccessor<String> {
    @Override
    public String key() {
        return CorrelationId.KEY;
    }

    @Override
    public String getValue() {
        return MDC.get(CorrelationId.KEY);
    }

    @Override
    public void setValue(String value) {
        MDC.put(CorrelationId.KEY, value);
    }

    @Override
    public void setValue() {
        MDC.remove(CorrelationId.KEY);
    }
}
