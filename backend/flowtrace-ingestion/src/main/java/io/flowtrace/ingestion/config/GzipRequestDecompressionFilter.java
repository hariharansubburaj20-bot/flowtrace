package io.flowtrace.ingestion.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GzipRequestDecompressionFilter extends OncePerRequestFilter {

    public static final int DEFAULT_MAX_DECOMPRESSED_BYTES = 10 * 1024 * 1024;
    private static final int READ_BUFFER_SIZE = 8192;

    private final int maxDecompressedBytes;

    public GzipRequestDecompressionFilter() {
        this(DEFAULT_MAX_DECOMPRESSED_BYTES);
    }

    @Autowired
    public GzipRequestDecompressionFilter(
            @Value("${flowtrace.ingestion.max-decompressed-bytes:" + DEFAULT_MAX_DECOMPRESSED_BYTES + "}") int maxDecompressedBytes) {
        if (maxDecompressedBytes <= 0) {
            throw new IllegalArgumentException("maxDecompressedBytes must be positive");
        }
        this.maxDecompressedBytes = maxDecompressedBytes;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!isGzipEncoded(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        byte[] decompressedBytes;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[READ_BUFFER_SIZE];
            long totalRead = 0;

            try (GZIPInputStream gzipInputStream = new GZIPInputStream(request.getInputStream())) {
                int bytesRead;
                while ((bytesRead = gzipInputStream.read(buffer)) != -1) {
                    totalRead += bytesRead;
                    if (totalRead > maxDecompressedBytes) {
                        writeError(
                                response,
                                HttpStatus.PAYLOAD_TOO_LARGE.value(),
                                "PAYLOAD_TOO_LARGE",
                                "Decompressed request payload exceeds maximum allowed size of " + maxDecompressedBytes + " bytes"
                        );
                        return;
                    }
                    out.write(buffer, 0, bytesRead);
                }
            }
            decompressedBytes = out.toByteArray();
        } catch (IOException ex) {
            writeError(
                    response,
                    HttpStatus.BAD_REQUEST.value(),
                    "INVALID_GZIP_PAYLOAD",
                    "Invalid gzip-compressed request body"
            );
            return;
        }

        HttpServletRequest wrappedRequest = new DecompressedRequestWrapper(request, decompressedBytes);
        filterChain.doFilter(wrappedRequest, response);
    }

    private static boolean isGzipEncoded(HttpServletRequest request) {
        Enumeration<String> encodings = request.getHeaders(HttpHeaders.CONTENT_ENCODING);
        if (encodings == null) {
            return false;
        }
        while (encodings.hasMoreElements()) {
            String value = encodings.nextElement();
            if (value != null && value.toLowerCase(Locale.ROOT).contains("gzip")) {
                return true;
            }
        }
        return false;
    }

    private static void writeError(
            HttpServletResponse response,
            int status,
            String code,
            String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    private static final class DecompressedRequestWrapper extends HttpServletRequestWrapper {

        private final byte[] body;

        private DecompressedRequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            return new ByteArrayServletInputStream(body);
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), resolveCharset()));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }

        @Override
        public String getHeader(String name) {
            if (HttpHeaders.CONTENT_ENCODING.equalsIgnoreCase(name)) {
                return null;
            }
            if (HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)) {
                return String.valueOf(body.length);
            }
            return super.getHeader(name);
        }

        @Override
        public int getIntHeader(String name) {
            if (HttpHeaders.CONTENT_ENCODING.equalsIgnoreCase(name)) {
                return -1;
            }
            if (HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)) {
                return body.length;
            }
            return super.getIntHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (HttpHeaders.CONTENT_ENCODING.equalsIgnoreCase(name)) {
                return Collections.emptyEnumeration();
            }
            if (HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)) {
                return Collections.enumeration(List.of(String.valueOf(body.length)));
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = new ArrayList<>();
            boolean hasContentLength = false;
            Enumeration<String> originalNames = super.getHeaderNames();
            while (originalNames != null && originalNames.hasMoreElements()) {
                String name = originalNames.nextElement();
                if (HttpHeaders.CONTENT_ENCODING.equalsIgnoreCase(name)) {
                    continue;
                }
                if (HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)) {
                    if (!hasContentLength) {
                        names.add(name);
                        hasContentLength = true;
                    }
                    continue;
                }
                names.add(name);
            }
            if (!hasContentLength) {
                names.add(HttpHeaders.CONTENT_LENGTH);
            }
            return Collections.enumeration(names);
        }

        private Charset resolveCharset() {
            String encoding = getCharacterEncoding();
            if (encoding != null && !encoding.isBlank()) {
                try {
                    return Charset.forName(encoding);
                } catch (IllegalArgumentException ignored) {
                    // Fall back to UTF-8
                }
            }
            return StandardCharsets.UTF_8;
        }
    }

    private static final class ByteArrayServletInputStream extends ServletInputStream {

        private final ByteArrayInputStream delegate;

        private ByteArrayServletInputStream(byte[] body) {
            this.delegate = new ByteArrayInputStream(body);
        }

        @Override
        public boolean isFinished() {
            return delegate.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            // In-memory buffer is immediately ready
        }

        @Override
        public int read() {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) {
            return delegate.read(b, off, len);
        }
    }
}
