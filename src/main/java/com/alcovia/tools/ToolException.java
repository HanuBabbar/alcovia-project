package com.alcovia.tools;

/**
 * Domain exception mapped directly to the API error envelope:
 * {@code {"ok": false, "error": {"code": "...", "message": "..."}}}.
 */
public class ToolException extends RuntimeException {

    public enum ErrorCode {
        FORBIDDEN("forbidden", 403),
        NOT_FOUND("not_found", 404),
        INVALID_REQUEST("invalid_request", 400),
        NEEDS_CLARIFICATION("needs_clarification", 409);

        private final String wireName;
        private final int httpStatus;

        ErrorCode(String wireName, int httpStatus) {
            this.wireName = wireName;
            this.httpStatus = httpStatus;
        }

        public String wireName() {
            return wireName;
        }

        public int httpStatus() {
            return httpStatus;
        }
    }

    private final ErrorCode code;

    public ToolException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }

    public static ToolException forbidden(String message) {
        return new ToolException(ErrorCode.FORBIDDEN, message);
    }

    public static ToolException notFound(String message) {
        return new ToolException(ErrorCode.NOT_FOUND, message);
    }

    public static ToolException invalidRequest(String message) {
        return new ToolException(ErrorCode.INVALID_REQUEST, message);
    }

    public static ToolException needsClarification(String message) {
        return new ToolException(ErrorCode.NEEDS_CLARIFICATION, message);
    }
}
