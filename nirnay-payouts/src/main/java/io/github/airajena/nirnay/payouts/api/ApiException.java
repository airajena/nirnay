package io.github.airajena.nirnay.payouts.api;

/** Ends a request with one of the documented errors. */
final class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final String detail;

    ApiException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
        this.detail = detail;
    }

    static ApiException invalid(String detail) {
        return new ApiException(ErrorCode.INVALID_REQUEST, detail);
    }

    /** The same words for "does not exist" and "belongs to somebody else". */
    static ApiException notFound(String what) {
        return new ApiException(ErrorCode.NOT_FOUND, "There is no such " + what + ".");
    }

    ErrorCode code() {
        return code;
    }

    String detail() {
        return detail;
    }
}
