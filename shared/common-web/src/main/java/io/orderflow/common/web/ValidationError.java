package io.orderflow.common.web;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.util.StringUtils;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** One public validation failure. The path "$" denotes the request as a whole. */
public record ValidationError(String field, String message) {
    private static final String INVALID = "Недопустимое значение.";
    private static final String FORMAT = "Неверный формат значения.";

    static List<ValidationError> from(Exception exception) {
        var errors = new ArrayList<ValidationError>();
        if (exception instanceof MethodArgumentNotValidException ex) {
            ex.getAllErrors().forEach(error -> errors.add(of("$", error)));
        } else if (exception instanceof HandlerMethodValidationException ex) {
            for (var result : ex.getParameterValidationResults()) {
                String name = requestName(result.getMethodParameter());
                if (result.getContainerIndex() != null) {
                    name += "[" + result.getContainerIndex() + "]";
                }
                for (var error : result.getResolvableErrors()) {
                    errors.add(of(name, error));
                }
            }
            ex.getCrossParameterValidationResults().forEach(error -> errors.add(of("$", error)));
        } else if (exception instanceof MissingServletRequestParameterException ex) {
            errors.add(new ValidationError(ex.getParameterName(), "Обязательный параметр отсутствует."));
        } else if (exception instanceof MissingRequestHeaderException ex) {
            errors.add(new ValidationError(ex.getHeaderName(), "Обязательный заголовок отсутствует."));
        } else if (exception instanceof MethodArgumentTypeMismatchException ex) {
            errors.add(new ValidationError(ex.getName(), FORMAT));
        }
        errors.sort(Comparator.comparing(ValidationError::field).thenComparing(ValidationError::message));
        return errors;
    }

    private static ValidationError of(String name, MessageSourceResolvable error) {
        if (error instanceof FieldError fieldError) {
            name = fieldError.getField();
            if (fieldError.isBindingFailure()) {
                return new ValidationError(name, FORMAT);
            }
        }
        String message = error.getDefaultMessage();
        return new ValidationError(name, StringUtils.hasText(message) ? message : INVALID);
    }

    private static String requestName(MethodParameter parameter) {
        var query = parameter.getParameterAnnotation(RequestParam.class);
        if (query != null && StringUtils.hasText(query.name())) {
            return query.name();
        }
        var path = parameter.getParameterAnnotation(PathVariable.class);
        if (path != null && StringUtils.hasText(path.name())) {
            return path.name();
        }
        var header = parameter.getParameterAnnotation(RequestHeader.class);
        if (header != null && StringUtils.hasText(header.name())) {
            return header.name();
        }
        return parameter.getParameterName() == null ? "$" : parameter.getParameterName();
    }
}
