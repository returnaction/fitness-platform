package io.github.returnaction.fitness.videoproof.shared.web.error;

import java.util.List;

/** Единый формат ошибок HTTP API Video Proof. */
public record ApiErrorResponse(Error error) {

    public record Error(String code, String message, List<ErrorDetail> details, String requestId) {

        public Error {
            details = List.copyOf(details);
        }
    }

    public record ErrorDetail(String field, String code) {
    }
}
