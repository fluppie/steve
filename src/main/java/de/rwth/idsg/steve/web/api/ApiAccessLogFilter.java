/*
 * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
 * Copyright (C) 2013-2026 SteVe Community Team
 * All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package de.rwth.idsg.steve.web.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Own addition (branch production): measuring log of the REST API, observation only.
 *
 * One JSON line per API call to the logger {@link #LOGGER_NAME} (own file, see logback-spring-prod.xml): time,
 * account, client IP, method, path, names of the query parameters (values only for parameters that cannot contain
 * personal data or tag IDs), status, duration and response size. Failed sign-ins show up as status 401 with
 * auth "failed". Never logged: the password, the Authorization header, request or response bodies.
 *
 * The filter runs before Spring Security, so it also sees rejected calls. It does not change the behaviour or the
 * responses of the API: it only wraps the response output stream to count bytes.
 */
public class ApiAccessLogFilter extends OncePerRequestFilter {

    public static final String LOGGER_NAME = "steve.api-access";

    private static final Logger ACCESS_LOG = LoggerFactory.getLogger(LOGGER_NAME);
    private static final Logger LOG = LoggerFactory.getLogger(ApiAccessLogFilter.class);

    /**
     * Query parameters whose VALUES may be logged: enums, flags, dates, connector and charge box ids. Everything else
     * (idTag, parentIdTag, note, userId, primary keys, ...) is logged by name only.
     */
    private static final Set<String> VALUE_ALLOWED = Set.of(
        "type", "periodType", "returnCSV", "expired", "inTransaction", "blocked", "userFilter",
        "from", "to", "connectorId", "chargeBoxId"
    );
    private static final int MAX_VALUE_LENGTH = 40;
    private static final int MAX_FIELD_LENGTH = 200;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {

        long start = System.nanoTime();
        CountingResponse counting = new CountingResponse(response);
        int status = -1;
        try {
            chain.doFilter(request, counting);
            status = counting.getStatus();
        } catch (IOException | ServletException | RuntimeException e) {
            status = 500;
            throw e;
        } finally {
            try {
                long durationMs = (System.nanoTime() - start) / 1_000_000;
                ACCESS_LOG.info(line(request, counting, status, durationMs));
            } catch (RuntimeException e) {
                // the measuring log must never break the API
                LOG.warn("Could not write API access log line", e);
            }
        }
    }

    private static String line(HttpServletRequest request, CountingResponse response, int status, long durationMs) {
        String account = account(request);
        String auth;
        if (account == null) {
            auth = "none";
        } else if (status == HttpServletResponse.SC_UNAUTHORIZED) {
            auth = "failed";
        } else {
            auth = "ok";
        }

        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (path != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }

        StringBuilder sb = new StringBuilder(256).append('{');
        field(sb, "ts", OffsetDateTime.now().truncatedTo(ChronoUnit.MILLIS).toString()).append(',');
        field(sb, "account", account).append(',');
        field(sb, "auth", auth).append(',');
        field(sb, "ip", request.getRemoteAddr()).append(',');
        // observed only, never trusted: shows whether a proxy sits in front
        field(sb, "fwd", request.getHeader("X-Forwarded-For")).append(',');
        field(sb, "method", request.getMethod()).append(',');
        field(sb, "path", path).append(',');
        sb.append("\"params\":").append(params(request)).append(',');
        sb.append("\"status\":").append(status).append(',');
        sb.append("\"ms\":").append(durationMs).append(',');
        sb.append("\"bytes\":").append(response.size());
        return sb.append('}').toString();
    }

    /**
     * Account name from the Basic Authorization header: only the part before the colon. The password and the header
     * itself are never stored.
     */
    private static String account(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            return null;
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon < 0 ? "<invalid>" : decoded.substring(0, colon);
        } catch (IllegalArgumentException e) {
            return "<invalid>";
        }
    }

    /**
     * Parameters of the query string only (parsed here, so a request body is never read).
     */
    private static String params(HttpServletRequest request) {
        Map<String, List<String>> params = new TreeMap<>();
        String query = request.getQueryString();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String name = decode(eq < 0 ? pair : pair.substring(0, eq));
                String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
                params.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
        }

        StringBuilder sb = new StringBuilder().append('{');
        boolean first = true;
        for (Map.Entry<String, List<String>> e : params.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            if (VALUE_ALLOWED.contains(e.getKey())) {
                String value = String.join("|", e.getValue());
                if (value.length() > MAX_VALUE_LENGTH) {
                    value = value.substring(0, MAX_VALUE_LENGTH) + "...";
                }
                field(sb, e.getKey(), value);
            } else {
                // name only
                field(sb, e.getKey(), null);
            }
        }
        return sb.append('}').toString();
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    private static StringBuilder field(StringBuilder sb, String name, String value) {
        sb.append('"').append(escape(name)).append("\":");
        if (value == null) {
            return sb.append("null");
        }
        if (value.length() > MAX_FIELD_LENGTH) {
            value = value.substring(0, MAX_FIELD_LENGTH) + "...";
        }
        return sb.append('"').append(escape(value)).append('"');
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * Counts the bytes written through the output stream. Everything else is passed through unchanged. Responses
     * written through a Writer are not counted; for those the Content-Length header is used when present, else -1.
     */
    private static final class CountingResponse extends HttpServletResponseWrapper {

        private CountingStream stream;

        CountingResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (stream == null) {
                stream = new CountingStream(super.getOutputStream());
            }
            return stream;
        }

        long size() {
            if (stream != null) {
                return stream.count;
            }
            String contentLength = getHeader(HttpHeaders.CONTENT_LENGTH);
            if (contentLength != null) {
                try {
                    return Long.parseLong(contentLength);
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
            return -1;
        }
    }

    private static final class CountingStream extends ServletOutputStream {

        private final ServletOutputStream delegate;
        private long count;

        CountingStream(ServletOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            delegate.setWriteListener(writeListener);
        }
    }
}
