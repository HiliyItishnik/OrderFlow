package io.orderflow.common.web;

import java.net.URI;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
    private static final ApiProblemType VALIDATION_FAILED =
            new ApiProblemType("VALIDATION_FAILED", HttpStatus.BAD_REQUEST, "Validation failed");

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleApiException(ApiException ex, ServletWebRequest request) {
        return respond(ex, ex.getType(), ex.getMessage(), HttpHeaders.EMPTY, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex, ServletWebRequest request) {
        ResponseStatus annotation = AnnotatedElementUtils.findMergedAnnotation(ex.getClass(), ResponseStatus.class);
        HttpStatus status = annotation == null ? HttpStatus.INTERNAL_SERVER_ERROR : annotation.code();
        return handleExceptionInternal(ex, null, HttpHeaders.EMPTY, status, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        if (status == null || !status.isError()) {
            return super.handleExceptionInternal(ex, body, headers, statusCode, request);
        }
        if (status == HttpStatus.BAD_REQUEST) {
            var errors = ValidationError.from(ex);
            if (!errors.isEmpty()) {
                var problem = VALIDATION_FAILED.create("Проверьте указанные поля запроса.", requestPath(request));
                problem.setProperty("errors", errors);
                return respond(ex, problem, headers, request);
            }
        }
        if (status.is5xxServerError()) {
            logger.error("Request failed with HTTP " + status.value(), ex);
        }
        var type = new ApiProblemType(status.name(), status, status.getReasonPhrase());
        String detail = switch (status) {
            case BAD_REQUEST -> "Проверьте параметры и формат тела запроса.";
            case NOT_FOUND -> "Ресурс не найден.";
            case METHOD_NOT_ALLOWED -> "Метод не поддерживается для этого ресурса.";
            case UNSUPPORTED_MEDIA_TYPE -> "Формат тела запроса не поддерживается.";
            case INTERNAL_SERVER_ERROR -> "Сервер не смог обработать запрос.";
            case SERVICE_UNAVAILABLE -> "Сервис временно недоступен.";
            default -> status.getReasonPhrase();
        };
        return respond(ex, type, detail, headers, request);
    }

    private ResponseEntity<Object> respond(Exception ex, ApiProblemType type, String detail,
            HttpHeaders headers, WebRequest request) {
        return respond(ex, type.create(detail, requestPath(request)), headers, request);
    }

    private ResponseEntity<Object> respond(Exception ex, ProblemDetail problem,
            HttpHeaders headers, WebRequest request) {
        var responseHeaders = new HttpHeaders();
        responseHeaders.putAll(headers);
        responseHeaders.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        HttpStatus status = HttpStatus.valueOf(problem.getStatus());
        return super.handleExceptionInternal(ex, problem, responseHeaders, status, request);
    }

    private static URI requestPath(WebRequest request) {
        String path = ((ServletWebRequest) request).getRequest().getRequestURI();
        // A malformed request target must not cause another failure while rendering the error.
        if (path.startsWith("/") && !path.startsWith("//")) {
            try {
                return URI.create(path);
            } catch (IllegalArgumentException ignored) {
                return URI.create("/");
            }
        }
        return URI.create("/");
    }
}
