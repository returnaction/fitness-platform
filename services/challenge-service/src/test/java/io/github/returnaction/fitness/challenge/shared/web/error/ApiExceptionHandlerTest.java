package io.github.returnaction.fitness.challenge.shared.web.error;

import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler(org.mockito.Mockito.mock());

    @Test
    void logsUnexpectedErrorLocationWithoutPrivateMessages() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE, "test-request-id");
        IllegalStateException exception = new IllegalStateException("private outer message",
            new IllegalArgumentException("private cause message"));
        exception.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("example.PublicationService", "publish", "PublicationService.java", 42)
        });
        Logger logger = (Logger) LoggerFactory.getLogger(ApiExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<ApiErrorResponse> response = handler.handleUnexpected(exception, request);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(response.getBody().error().code()).isEqualTo("internal_error");
            assertThat(response.getBody().error().requestId()).isEqualTo("test-request-id");
            assertThat(response.getBody().error().message()).isEqualTo("Unexpected server error.");
            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.getFirst();
            assertThat(event.getFormattedMessage())
                .contains("test-request-id", "java.lang.IllegalStateException",
                    "java.lang.IllegalArgumentException", "PublicationService.java:42")
                .doesNotContain("private outer message", "private cause message");
            assertThat(event.getThrowableProxy()).isNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void returnsNestedFieldPathAndValidationCode() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE, "validation-request-id");
        String field = "days[6].tasks[0].targetValue";
        BeanPropertyBindingResult binding = new BeanPropertyBindingResult(new Object(), "publication");
        binding.addError(new FieldError("publication", field, 0, false,
            new String[] {"Positive"}, null, "must be positive"));
        MethodArgumentNotValidException exception = mock(MethodArgumentNotValidException.class);
        when(exception.getBindingResult()).thenReturn(binding);

        ResponseEntity<ApiErrorResponse> response = handler.handleValidation(exception, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        ApiErrorResponse.Error error = response.getBody().error();
        assertThat(error.code()).isEqualTo("validation_error");
        assertThat(error.requestId()).isEqualTo("validation-request-id");
        assertThat(error.details()).containsExactly(new ApiErrorResponse.ErrorDetail(field, "out_of_range"));
    }
}
