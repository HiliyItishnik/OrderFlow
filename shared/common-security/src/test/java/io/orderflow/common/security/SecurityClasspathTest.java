package io.orderflow.common.security;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertNull;

class SecurityClasspathTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "org/springframework/web/servlet/DispatcherServlet.class",
        "org/springframework/web/reactive/DispatcherHandler.class"
    })
    void sharedSecurityDoesNotPullInAWebStack(String resource) {
        assertNull(getClass().getClassLoader().getResource(resource), resource);
    }
}
