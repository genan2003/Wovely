package com.wovely.wovely.idempotency;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import com.wovely.common.error.ErrorBody;
import com.wovely.wovely.security.services.UserDetailsImpl;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Makes core's POSTs that move money or stock safe to repeat (PLAN.md 10.4, ADR 0017). With an {@code Idempotency-Key}
 * header the request runs once; a repeat gets the stored response plus {@code Idempotency-Replayed: true}. The header
 * is optional. Top-ups are handled the same way by payments. Runs after Spring Security, so keys are scoped to the signed-in user.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    public static final String KEY_HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotency-Replayed";

    /** Endpoints that honour the header. */
    static final Set<String> PATHS = Set.of("/api/orders", "/api/returns");

    /** The body is held in memory for the fingerprint; the largest valid request is a few KB. */
    static final int MAX_BODY_BYTES = 256 * 1024;

    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z0-9_-]{16,128}");
    private static final Logger logger = LoggerFactory.getLogger(IdempotencyFilter.class);

    private final IdempotencyStore store;

    public IdempotencyFilter(IdempotencyStore store) {
        this.store = store;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getHeader(KEY_HEADER) == null || !"POST".equals(request.getMethod())
                || !PATHS.contains(request.getRequestURI()) || userId() == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(KEY_HEADER);
        if (!VALID_KEY.matcher(key).matches()) {
            reject(request, response, HttpStatus.BAD_REQUEST,
                    KEY_HEADER + " must be 16 to 128 letters, digits, '-' or '_' (a UUID works)");
            return;
        }
        String userId = userId();
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            reject(request, response, HttpStatus.CONTENT_TOO_LARGE, "The request is too large");
            return;
        }
        String fingerprint = fingerprint(request.getRequestURI(), body);

        Optional<IdempotencyStore.Entry> earlier;
        try {
            earlier = store.claim(userId, key, fingerprint);
        } catch (DataAccessException e) {
            // The caller asked for "at most once" and we can't promise it: refuse before anything happens
            logger.error("Idempotency store unavailable, refusing {}", request.getRequestURI(), e);
            response.setHeader(HttpHeaders.RETRY_AFTER, "5");
            reject(request, response, HttpStatus.SERVICE_UNAVAILABLE, "Nothing was changed. Try again in a moment");
            return;
        }
        if (earlier.isPresent()) {
            answerFrom(earlier.get(), fingerprint, request, response);
            return;
        }

        ContentCachingResponseWrapper recorded = new ContentCachingResponseWrapper(response);
        // If this throws, the outcome is unknown and the key stays claimed: a repeat must not run the request again
        chain.doFilter(new BufferedRequest(request, body), recorded);
        remember(userId, key, fingerprint, recorded);
        recorded.copyBodyToResponse();
    }

    private void answerFrom(IdempotencyStore.Entry earlier, String fingerprint, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        if (!earlier.fingerprint().equals(fingerprint)) {
            reject(request, response, HttpStatus.UNPROCESSABLE_CONTENT,
                    "This " + KEY_HEADER + " was already used for a different request");
        } else if (earlier.inProgress()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "2");
            reject(request, response, HttpStatus.CONFLICT, "Your first request is still being processed");
        } else {
            response.setStatus(earlier.status());
            response.setContentType(earlier.contentType());
            response.setHeader(REPLAYED_HEADER, "true");
            response.getOutputStream().write(earlier.body().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Keeps successes, and 500s because an unexpected error may have come after money moved. Every other error is a
     * deliberate refusal that left nothing behind, so its key is freed and the same request may succeed later. A 504
     * means "still being worked on" (an order that will be placed, see CheckoutSaga): the key stays claimed.
     */
    private void remember(String userId, String key, String fingerprint, ContentCachingResponseWrapper answer) {
        int status = answer.getStatus();
        if (status == HttpStatus.GATEWAY_TIMEOUT.value()) {
            return;
        }
        try {
            if (status < 400 || status == 500) {
                store.complete(userId, key, fingerprint, status, answer.getContentType(),
                        new String(answer.getContentAsByteArray(), StandardCharsets.UTF_8));
            } else {
                store.release(userId, key);
            }
        } catch (DataAccessException e) {
            // The key stays claimed: repeats get 409 instead of a second order
            logger.error("Could not store the outcome ({}) of an idempotent request", status, e);
        }
    }

    private static void reject(HttpServletRequest request, HttpServletResponse response, HttpStatus status,
            String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(ErrorBody.json(status, message, request.getRequestURI()));
    }

    private static String userId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof UserDetailsImpl me ? me.getId() : null;
    }

    private static String fingerprint(String path, byte[] body) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(path.getBytes(StandardCharsets.UTF_8));
            sha.update((byte) '\n');
            return HexFormat.of().formatHex(sha.digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every JRE ships SHA-256
        }
    }

    /** The request with its body, already read for the fingerprint, readable again. */
    private static final class BufferedRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BufferedRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("Covered endpoints read the body synchronously");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
