package dev.ledgerly.ratelimit.internal.web;

import dev.ledgerly.ratelimit.internal.application.Decision;
import dev.ledgerly.ratelimit.internal.application.FailOpenRateLimiter;
import dev.ledgerly.ratelimit.internal.application.Subject;
import dev.ledgerly.ratelimit.internal.application.Subjects;
import dev.ledgerly.shared.problem.ProblemType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Takes a token from the bucket of the merchant or user a request is made by, and refuses the request with 429 when
 * there is none.
 *
 * <p>It runs after authentication, which tells whose bucket it is, and before any handler, so a refused request has
 * done nothing: in particular it has not used up its {@code Idempotency-Key}, and a retry with the same key runs the
 * request rather than replaying the refusal. Requests that are not authenticated are not limited here.
 *
 * <p>Responses to limited requests carry {@code RateLimit-Limit} (the bucket's capacity), {@code RateLimit-Remaining}
 * and {@code RateLimit-Reset} (seconds until the bucket is full). A request let through because the store could not
 * decide carries none of them.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private final Subjects subjects;
    private final FailOpenRateLimiter limiter;
    private final JsonMapper json;
    private final Timer check;
    private final Counter allowed;
    private final Counter limited;

    public RateLimitFilter(Subjects subjects, FailOpenRateLimiter limiter, JsonMapper json, MeterRegistry registry) {
        this.subjects = subjects;
        this.limiter = limiter;
        this.json = json;
        this.check = Timer.builder("ledgerly.ratelimit.check")
                .description("Time the rate limit filter takes to decide, the store included")
                .register(registry);
        this.allowed = requests(registry, "allowed");
        this.limited = requests(registry, "limited");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        Optional<Subject> subject = subjects.current();
        Optional<Decision> decision = subject.flatMap(who -> limiter.take(who.key(), who.quota()));
        check.record(Duration.ofNanos(System.nanoTime() - start));
        if (subject.isEmpty() || decision.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        Subject who = subject.get();
        Decision taken = decision.get();
        response.setHeader("RateLimit-Limit", Long.toString(who.quota().burst()));
        response.setHeader("RateLimit-Remaining", Long.toString(taken.remaining()));
        response.setHeader("RateLimit-Reset", Long.toString(wholeSeconds(taken.untilFull())));
        if (taken.allowed()) {
            allowed.increment();
            chain.doFilter(request, response);
            return;
        }
        limited.increment();
        refuse(request, response, who, taken);
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, Subject who, Decision taken)
            throws IOException {
        long retryAfter = Math.max(1, wholeSeconds(taken.retryAfter()));
        response.setStatus(ProblemType.RATE_LIMITED.status().value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
        ProblemDetail problem =
                ProblemType.RATE_LIMITED.toProblemDetail("Too many requests for this %s: the quota is %s."
                        .formatted(who.kind(), who.quota().describe()));
        problem.setInstance(URI.create(request.getRequestURI()));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }

    private static long wholeSeconds(Duration duration) {
        long seconds = duration.toSeconds();
        return duration.equals(Duration.ofSeconds(seconds)) ? seconds : seconds + 1;
    }

    private static Counter requests(MeterRegistry registry, String outcome) {
        return Counter.builder("ledgerly.ratelimit.requests")
                .description("Requests the rate limit decided on")
                .tag("outcome", outcome)
                .register(registry);
    }
}
