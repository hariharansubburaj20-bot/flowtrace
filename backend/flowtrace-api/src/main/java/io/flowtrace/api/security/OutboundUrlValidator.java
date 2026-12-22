package io.flowtrace.api.security;

import io.flowtrace.api.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Validates outbound HTTP(S) URLs to prevent Server-Side Request Forgery (SSRF).
 * Enforces:
 * <ul>
 *   <li>Only {@code http} or {@code https} schemes with non-blank host</li>
 *   <li>No embedded userinfo ({@code user:pass@host})</li>
 *   <li>DNS resolution blocking loopback, link-local (IMDS), RFC1918, IPv6 ULA, unspecified, multicast, and CGNAT</li>
 *   <li>Optional explicit allowlist ({@code flowtrace.security.outbound-allowlist}, comma-separated {@code host} or {@code host:port})</li>
 * </ul>
 * Note: Callers should also disable automatic HTTP redirects using {@link #createNonRedirectingRequestFactory(int, int)}.
 */
@Component
public class OutboundUrlValidator {

    private static final Set<String> BLOCKED_HOSTNAMES = Set.of(
            "localhost",
            "metadata.google.internal",
            "metadata.goog",
            "metadata"
    );

    private final List<AllowlistEntry> allowlist;
    private final DnsResolver dnsResolver;

    @Autowired
    public OutboundUrlValidator(
            @Value("${flowtrace.security.outbound-allowlist:}") String allowlistCsv) {
        this(allowlistCsv, InetAddress::getAllByName);
    }

    public OutboundUrlValidator(String allowlistCsv, DnsResolver dnsResolver) {
        this.allowlist = parseAllowlist(allowlistCsv);
        this.dnsResolver = dnsResolver != null ? dnsResolver : InetAddress::getAllByName;
    }

    public URI validate(String rawUrl, String errorCode) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL is required");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Malformed URL");
        }

        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must use http:// or https://");
        }

        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must not contain embedded user credentials");
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority != null && rawAuthority.contains("@")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must not contain embedded user credentials");
        }

        String host = normalizeHost(uri.getHost());
        if (host == null || host.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must contain a valid host");
        }

        int effectivePort = uri.getPort() != -1 ? uri.getPort() : ("https".equals(scheme) ? 443 : 80);

        if (isAllowlisted(host, effectivePort)) {
            return uri;
        }

        if (BLOCKED_HOSTNAMES.contains(host) || host.endsWith(".localhost")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Outbound URL host is blocked by security policy");
        }

        InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(host);
        } catch (UnknownHostException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Outbound URL host could not be resolved");
        }

        if (addresses == null || addresses.length == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Outbound URL host resolved to no addresses");
        }

        for (InetAddress address : addresses) {
            if (isBlockedAddress(address)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, errorCode,
                        "Outbound URL resolves to a blocked private, loopback, or link-local address");
            }
        }

        return uri;
    }

    /**
     * Validates browser-side redirect URLs (scheme and userinfo only; does not DNS-resolve).
     */
    public URI validateRedirectSyntax(String rawUrl, String errorCode) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL is required");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "Malformed URL");
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must use http:// or https://");
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null
                || (uri.getRawAuthority() != null && uri.getRawAuthority().contains("@"))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must not contain embedded user credentials");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, errorCode, "URL must contain a valid host");
        }
        return uri;
    }

    public static SimpleClientHttpRequestFactory createNonRedirectingRequestFactory(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }

    private boolean isAllowlisted(String normalizedHost, int effectivePort) {
        for (AllowlistEntry entry : allowlist) {
            if (entry.host().equalsIgnoreCase(normalizedHost)
                    && (entry.port() == null || entry.port() == effectivePort)) {
                return true;
            }
        }
        return false;
    }

    static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isBlockedIpv4(bytes);
        }
        if (bytes.length == 16) {
            // IPv4-mapped IPv6 (::ffff:a.b.c.d)
            if (isIpv4MappedIpv6(bytes)) {
                byte[] v4 = new byte[]{bytes[12], bytes[13], bytes[14], bytes[15]};
                return isBlockedIpv4(v4);
            }
            int first = bytes[0] & 0xFF;
            int second = bytes[1] & 0xFF;
            // IPv6 Unique Local Address fc00::/7 (covers AWS IPv6 IMDS fd00:ec2::254)
            if ((first & 0xFE) == 0xFC) {
                return true;
            }
            // IPv6 link-local fe80::/10
            if (first == 0xFE && (second & 0xC0) == 0x80) {
                return true;
            }
            // IPv6 multicast ff00::/8
            return first == 0xFF;
        }
        return true;
    }

    private static boolean isBlockedIpv4(byte[] bytes) {
        int b0 = bytes[0] & 0xFF;
        int b1 = bytes[1] & 0xFF;

        // 0.0.0.0/8 (unspecified / "this network")
        if (b0 == 0) return true;
        // 10.0.0.0/8 (RFC1918)
        if (b0 == 10) return true;
        // 100.64.0.0/10 (CGNAT RFC6598)
        if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;
        // 127.0.0.0/8 (loopback)
        if (b0 == 127) return true;
        // 169.254.0.0/16 (link-local / cloud metadata 169.254.169.254)
        if (b0 == 169 && b1 == 254) return true;
        // 172.16.0.0/12 (RFC1918)
        if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
        // 192.168.0.0/16 (RFC1918)
        if (b0 == 192 && b1 == 168) return true;
        // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved)
        return b0 >= 224;
    }

    private static boolean isIpv4MappedIpv6(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) return false;
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    }

    private static List<AllowlistEntry> parseAllowlist(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<AllowlistEntry> entries = new ArrayList<>();
        for (String raw : csv.split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) {
                continue;
            }
            if (token.startsWith("[")) {
                int close = token.indexOf(']');
                if (close > 1) {
                    String host = normalizeHost(token.substring(1, close));
                    Integer port = null;
                    if (close + 1 < token.length() && token.charAt(close + 1) == ':') {
                        port = parsePort(token.substring(close + 2));
                    }
                    entries.add(new AllowlistEntry(host, port));
                    continue;
                }
            }
            int lastColon = token.lastIndexOf(':');
            if (lastColon > 0 && token.indexOf(':') == lastColon) {
                Integer port = parsePort(token.substring(lastColon + 1));
                if (port != null) {
                    entries.add(new AllowlistEntry(normalizeHost(token.substring(0, lastColon)), port));
                    continue;
                }
            }
            entries.add(new AllowlistEntry(normalizeHost(token), null));
        }
        return List.copyOf(entries);
    }

    private static Integer parsePort(String raw) {
        try {
            int p = Integer.parseInt(raw.trim());
            return (p >= 1 && p <= 65535) ? p : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return null;
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]") && normalized.length() > 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    @FunctionalInterface
    public interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private record AllowlistEntry(String host, Integer port) {
    }
}
