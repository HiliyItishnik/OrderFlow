package io.orderflow.auth.registration;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = RegistrationPassword.Validator.class)
public @interface RegistrationPassword {
    String message() default "Пароль должен содержать минимум 8 символов и занимать не более 72 байт в UTF-8.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<RegistrationPassword, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return value != null && value.length() <= 72 && !value.isBlank()
                    && value.codePointCount(0, value.length()) >= 8
                    && value.getBytes(StandardCharsets.UTF_8).length <= 72;
        }
    }
}
