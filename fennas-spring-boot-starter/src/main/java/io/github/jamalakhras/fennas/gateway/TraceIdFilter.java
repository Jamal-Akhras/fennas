package io.github.jamalakhras.fennas.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

final class TraceIdFilter extends OncePerRequestFilter {

    static final String HEADER = "X-Fennas-Trace-Id";
    static final String LOG_KEY = "traceId";
    static final String ATTRIBUTE = "fennas.traceId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = UUID.randomUUID().toString();
        request.setAttribute(ATTRIBUTE, traceId);
        response.setHeader(HEADER, traceId);
        UUID caller = AttemptHeaders.uuid(request.getHeader(AttemptHeaders.REQUEST_ID));
        if (caller != null) {
            response.setHeader(AttemptHeaders.REQUEST_ID, caller.toString());
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        MDC.put(LOG_KEY, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(LOG_KEY);
        }
    }
}
