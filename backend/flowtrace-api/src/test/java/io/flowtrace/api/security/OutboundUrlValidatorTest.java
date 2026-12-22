package io.flowtrace.api.security;

import io.flowtrace.api.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboundUrlValidatorTest {

    @Test
    void rejectsNonHttpSchemesAndUserinfo() {
        OutboundUrlValidator validator = new OutboundUrlValidator("", host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")});

        for (String bad : new String[]{
                "",
                "   ",
                "file:///etc/passwd",
                "ftp://example.com/file",
                "gopher://127.0.0.1:6379/_INFO",
                "javascript:alert(1)",
                "http://user:pass@example.com/hook",
                "https://token@example.com/hook",
                "http://example.com:80@127.0.0.1/hook"
        }) {
            assertThatThrownBy(() -> validator.validate(bad, "INVALID_URL"))
                    .as("Expected rejection for %s", bad)
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void blocksLoopbackLinkLocalMetadataRfc1918CgnatMulticastAndIpv6PrivateAddresses() throws Exception {
        Map<String, String> dns = Map.ofEntries(
                Map.entry("loop4.test", "127.0.0.1"),
                Map.entry("loop6.test", "::1"),
                Map.entry("imds.test", "169.254.169.254"),
                Map.entry("ll6.test", "fe80::1"),
                Map.entry("aws-imds6.test", "fd00:ec2::254"),
                Map.entry("rfc10.test", "10.0.0.5"),
                Map.entry("rfc172.test", "172.16.4.2"),
                Map.entry("rfc192.test", "192.168.1.10"),
                Map.entry("cgnat.test", "100.64.0.1"),
                Map.entry("unspec4.test", "0.0.0.0"),
                Map.entry("unspec6.test", "::"),
                Map.entry("mcast4.test", "224.0.0.1"),
                Map.entry("mcast6.test", "ff02::1"),
                Map.entry("v4mapped.test", "::ffff:169.254.169.254"),
                Map.entry("public.test", "93.184.216.34")
        );

        OutboundUrlValidator validator = new OutboundUrlValidator("", host -> {
            String ip = dns.get(host);
            if (ip == null) {
                throw new UnknownHostException(host);
            }
            return new InetAddress[]{InetAddress.getByName(ip)};
        });

        for (String host : dns.keySet()) {
            if ("public.test".equals(host)) {
                assertThatCode(() -> validator.validate("https://" + host + "/hook", "INVALID_URL"))
                        .doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> validator.validate("http://" + host + "/hook", "INVALID_URL"))
                        .as("Expected SSRF block for %s (%s)", host, dns.get(host))
                        .isInstanceOf(ApiException.class)
                        .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("INVALID_URL"));
            }
        }

        // Literal blocked hostnames and unresolved hosts fail closed
        assertThatThrownBy(() -> validator.validate("http://localhost:8080/hook", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validate("http://metadata.google.internal/computeMetadata/v1/", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validate("https://missing.invalid/hook", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void allowlistSupportsHostAndHostPortWhileStillBlockingBadSchemeAndUserinfo() {
        OutboundUrlValidator validator = new OutboundUrlValidator(
                "demo-stubs:8095, 127.0.0.1",
                host -> {
                    try {
                        return new InetAddress[]{InetAddress.getByName("127.0.0.1")};
                    } catch (UnknownHostException ex) {
                        throw new RuntimeException(ex);
                    }
                }
        );

        assertThatCode(() -> validator.validate("http://demo-stubs:8095/webhook", "INVALID_URL"))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validate("http://127.0.0.1:9000/hook", "INVALID_URL"))
                .doesNotThrowAnyException();

        // Wrong port on host:port allowlist entry is still blocked
        assertThatThrownBy(() -> validator.validate("http://demo-stubs:8080/admin", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
        // Allowlisted host still rejects non-http scheme and userinfo
        assertThatThrownBy(() -> validator.validate("ftp://demo-stubs:8095/file", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validate("http://admin:pw@demo-stubs:8095/hook", "INVALID_URL"))
                .isInstanceOf(ApiException.class);
    }
}
