package io.github.airajena.nirnay.payouts.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lets nothing through without a valid key. Paths that do not exist need one too, so a new endpoint cannot be open by
 * accident. Health and metrics are on another port.
 */
@Component
final class ApiKeyFilter extends OncePerRequestFilter {

    /** Our requests are a few hundred bytes. */
    private static final int LONGEST_BODY = 16 * 1024;

    private static final String BEARER = "Bearer ";

    private final ApiKeys keys;
    private final JsonMapper json;

    ApiKeyFilter(ApiKeys keys, JsonMapper json) {
        this.keys = keys;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // The server reads no more than the length that was announced. Without one there would be no limit.
        if (request.getContentLengthLong() > LONGEST_BODY || request.getHeader(HttpHeaders.TRANSFER_ENCODING) != null) {
            refuse(
                    response,
                    ErrorCode.INVALID_REQUEST,
                    "A request needs a Content-Length of at most " + LONGEST_BODY + " bytes.");
            return;
        }
        Optional<Caller> caller;
        try {
            caller = authenticate(request);
        } catch (DataAccessException e) {
            refuse(response, ErrorCode.UNAVAILABLE, "The service is not available at the moment.");
            return;
        }
        if (caller.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            refuse(response, ErrorCode.UNAUTHENTICATED, "A valid API key is required.");
            return;
        }
        request.setAttribute(Caller.ATTRIBUTE, caller.get());
        chain.doFilter(request, response);
    }

    private Optional<Caller> authenticate(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header == null || !header.startsWith(BEARER)
                ? Optional.empty()
                : keys.callerWith(header.substring(BEARER.length()));
    }

    /** Exceptions in a filter do not reach the {@link ErrorHandler}. */
    private void refuse(HttpServletResponse response, ErrorCode code, String detail) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(json.writeValueAsBytes(ErrorHandler.body(code, code.status(), detail)));
    }
}
