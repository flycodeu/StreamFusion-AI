package com.streamfusion.platform.common.web;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private final ApiErrorWriter writer;

    public ApiExceptionHandler(ApiErrorWriter writer) {
        this.writer = writer;
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex,
            Object body,
            HttpHeaders headers,
            HttpStatusCode statusCode,
            WebRequest request) {
        var servlet = (ServletWebRequest) request;
        if (servlet.getResponse() != null && servlet.getResponse().isCommitted()) return null;
        if (statusCode.is5xxServerError()) {
            request.setAttribute(RequestDiagnostics.EXCEPTION, ex, WebRequest.SCOPE_REQUEST);
            LOG.error("Request failed", ex);
        }
        Object details = null;
        if (ex instanceof BindException binding && statusCode.value() == 400) {
            List<ValidationDetails.FieldError> fields =
                    binding.getFieldErrors().stream()
                            .map(error -> error.getField())
                            .filter(ValidationDetails.FieldError::isValidFieldName)
                            .distinct()
                            .limit(ValidationDetails.MAX_FIELD_ERRORS)
                            .map(ValidationDetails.FieldError::invalid)
                            .toList();
            if (!fields.isEmpty()) details = new ValidationDetails(fields);
        } else if (ex instanceof HttpMessageNotReadableException unreadable
                && statusCode.value() == 400) {
            String field = readableTopLevelField(unreadable);
            if (ValidationDetails.FieldError.isValidFieldName(field)) {
                details =
                        new ValidationDetails(List.of(ValidationDetails.FieldError.invalid(field)));
            }
            LOG.warn(
                    "Unreadable request body cause={} field={}",
                    unreadable.getMostSpecificCause().getClass().getSimpleName(),
                    field == null ? "-" : field);
        }
        return writer.entity(
                servlet.getRequest(),
                statusCode.value(),
                ErrorCode.fromStatus(statusCode.value()),
                details,
                headers);
    }

    private static String readableTopLevelField(HttpMessageNotReadableException ex) {
        Throwable cause = ex.getCause();
        while (cause != null) {
            if (cause instanceof UnrecognizedPropertyException unrecognized) {
                return unrecognized.getPath().size() <= 1 ? unrecognized.getPropertyName() : null;
            }
            if (cause instanceof JsonMappingException mapping && mapping.getPath().size() == 1) {
                return mapping.getPath().getFirst().getFieldName();
            }
            cause = cause.getCause();
        }
        return null;
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Object> business(BusinessException ex, HttpServletRequest request) {
        request.setAttribute(RequestDiagnostics.REASON, ex.diagnosticReason());
        LOG.warn(
                "Business request rejected code={} reasonCode={}",
                ex.code(),
                ex.diagnosticReason());
        return writer.entity(
                request, ex.code().httpStatus(), ex.code(), ex.safeDetails(), new HttpHeaders());
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<Object> unauthenticated(
            AuthenticationException ex, HttpServletRequest request) {
        return writer.entity(request, 401, ErrorCode.UNAUTHORIZED, null, new HttpHeaders());
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Object> denied(AccessDeniedException ex, HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var trust = new AuthenticationTrustResolverImpl();
        ErrorCode code =
                authentication == null
                                || !authentication.isAuthenticated()
                                || trust.isAnonymous(authentication)
                        ? ErrorCode.UNAUTHORIZED
                        : ErrorCode.FORBIDDEN;
        return writer.entity(request, code.httpStatus(), code, null, new HttpHeaders());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> unexpected(Exception ex, HttpServletRequest request) {
        request.setAttribute(RequestDiagnostics.EXCEPTION, ex);
        LOG.error("Unhandled request exception", ex);
        return writer.entity(request, 500, ErrorCode.INTERNAL_ERROR, null, new HttpHeaders());
    }

    @ExceptionHandler({
        DataAccessResourceFailureException.class,
        QueryTimeoutException.class,
        CannotCreateTransactionException.class
    })
    public ResponseEntity<Object> dependencyUnavailable(Exception ex, HttpServletRequest request) {
        request.setAttribute(RequestDiagnostics.EXCEPTION, ex);
        LOG.warn("Request dependency unavailable");
        return writer.entity(
                request, 503, ErrorCode.DEPENDENCY_UNAVAILABLE, null, new HttpHeaders());
    }
}
