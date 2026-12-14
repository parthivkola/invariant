package com.invariant.agent;

import static com.invariant.agent.AgentFailure.Code.SECRET_REFERENCE_MISSING;
import static com.invariant.agent.AgentFailure.Code.TARGET_POLICY_DENIED;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import com.invariant.fixture.FixtureRequest;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;

record TargetRequest(HttpUriRequestBase http, String host, boolean allowPrivate, Set<String> privateValues) {
    private static final Pattern AMBIGUOUS_PATH = Pattern.compile("(?i)%(?:2f|5c|25|3f|23)");
    private static final Set<String> METADATA = Set.of("169.254.169.254", "169.254.170.2", "100.100.100.200",
            "168.63.129.16", "192.0.0.192", "fd00:ec2:0:0:0:0:0:254");

    static TargetRequest prepare(LocalTask task, String baseUrl, boolean allowPrivate) {
        URI uri;
        String hostname;
        try {
            URI base = URI.create(baseUrl);
            hostname = host(base.getHost());
            String scheme = base.getScheme().toLowerCase(Locale.ROOT);
            if (!Set.of("https", "http").contains(scheme) || base.getUserInfo() != null
                    || base.getRawQuery() != null || base.getRawFragment() != null
                    || base.getPort() == 0 || base.getPort() > 65535 || !task.hosts().contains(hostname)
                    || hostname.equals("metadata") || hostname.startsWith("metadata.")
                    || (hostname.indexOf(':') >= 0 && hostname.indexOf('%') >= 0)) {
                throw new IllegalArgumentException();
            }
            String prefix = base.getRawPath().isEmpty() ? "" : validatedPath(base.getRawPath()).replaceFirst("/$", "");
            String path = validatedPath(task.request().path());
            StringJoiner query = new StringJoiner("&");
            task.request().query().forEach(pair -> query.add(encode(pair.name()) + "=" + encode(pair.value())));
            uri = URI.create(scheme + "://" + base.getRawAuthority() + prefix + path
                    + (query.length() == 0 ? "" : "?" + query));
            if (uri.toASCIIString().length() > 8192) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException error) {
            throw new AgentFailure(TARGET_POLICY_DENIED);
        }

        var request = new HttpUriRequestBase(task.request().method().name(), uri);
        var secrets = new HashSet<String>();
        int headerBytes = 0;
        for (var entry : task.request().headers().entrySet()) {
            String value;
            if (entry.getValue() instanceof FixtureRequest.SecretReference ref) {
                value = task.secretRefs().contains(ref.secretRef()) ? System.getenv(ref.secretRef()) : null;
                if (value == null || value.isBlank() || !headerValue(value)) {
                    throw new AgentFailure(SECRET_REFERENCE_MISSING);
                }
                rememberSecret(secrets, entry.getKey(), value);
            } else {
                value = ((FixtureRequest.LiteralHeader) entry.getValue()).value();
            }
            headerBytes += entry.getKey().length() + value.length();
            if (headerBytes > 32768) {
                throw new AgentFailure(TARGET_POLICY_DENIED);
            }
            request.addHeader(entry.getKey(), value);
        }
        if (!secrets.isEmpty()) {
            try {
                ResponseRedactor.checkEnvelope(AgentJson.MAPPER.valueToTree(task.request().query()), secrets);
                if (task.request().body() != null) {
                    ResponseRedactor.checkEnvelope(task.request().body(), secrets);
                }
                for (var entry : task.request().headers().entrySet()) {
                    if (entry.getValue() instanceof FixtureRequest.LiteralHeader literal) {
                        ResponseRedactor.checkEnvelope(AgentJson.MAPPER.valueToTree(literal.value()), secrets);
                    }
                }
            } catch (AgentFailure error) {
                throw new AgentFailure(TARGET_POLICY_DENIED);
            }
        }
        // A target can echo its own origin or the request URL into an otherwise selected field.
        secrets.add(baseUrl);
        secrets.add(uri.toASCIIString());
        secrets.add(uri.getScheme() + "://" + uri.getRawAuthority());
        request.setHeader("Accept-Encoding", "gzip, identity");
        if (task.request().body() != null) {
            byte[] body = AgentJson.MAPPER.writeValueAsBytes(task.request().body());
            if (body.length > 65536) {
                throw new AgentFailure(TARGET_POLICY_DENIED);
            }
            request.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));
        }
        return new TargetRequest(request, hostname, allowPrivate, Set.copyOf(secrets));
    }

    InetAddress address() throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        // Validate the entire DNS answer, then use one address for the only connection attempt.
        for (InetAddress address : addresses) {
            if (disallowed(address, allowPrivate)) {
                throw new AgentFailure(TARGET_POLICY_DENIED);
            }
        }
        return addresses[0];
    }

    static boolean disallowed(InetAddress address, boolean allowPrivate) {
        byte[] bytes = address.getAddress();
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        boolean ipv4 = bytes.length == 4;
        // Reject nonroutable/broadcast destinations and IPv6 transition addresses that can embed IPv4.
        if (address.isAnyLocalAddress() || address.isMulticastAddress() || address.isLinkLocalAddress()
                || METADATA.contains(address.getHostAddress())
                || (ipv4 && (first == 0 || first == 169 && second == 254 || first >= 240))
                || (!ipv4 && ((first == 0x20 && second == 0x02)
                        || (first == 0x20 && second == 0x01 && bytes[2] == 0 && bytes[3] == 0)
                        || (first == 0x00 && second == 0x64 && bytes[2] == (byte) 0xff && bytes[3] == (byte) 0x9b)
                        || (first == 0 && second == 0 && !address.isLoopbackAddress())))) {
            return true;
        }
        return !allowPrivate && (address.isLoopbackAddress() || address.isSiteLocalAddress()
                || (ipv4 && first == 100 && second >= 64 && second <= 127)
                || (!ipv4 && (first & 0xfe) == 0xfc));
    }

    static String host(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException();
        }
        String clean = raw.toLowerCase(Locale.ROOT);
        if (clean.startsWith("[") && clean.endsWith("]")) {
            clean = clean.substring(1, clean.length() - 1);
        }
        return clean.endsWith(".") ? clean.substring(0, clean.length() - 1) : clean;
    }

    static boolean headerValue(String value) {
        return value.length() <= 8192 && value.chars()
                .noneMatch(c -> (c < 32 && c != '\t') || c == 127 || c > 255);
    }

    private static void rememberSecret(Set<String> secrets, String header, String value) {
        secrets.add(value);
        secrets.add(value.strip());
        if (header.equals("cookie")) {
            for (String cookie : value.split(";")) {
                int separator = cookie.indexOf('=');
                if (separator >= 0) {
                    String content = cookie.substring(separator + 1).strip();
                    if (!content.isEmpty()) {
                        secrets.add(content);
                    }
                }
            }
        }
        String[] parts = value.strip().split("[ \t]+", 2);
        if (parts.length == 2 && (parts[0].equalsIgnoreCase("Bearer") || parts[0].equalsIgnoreCase("Basic"))) {
            secrets.add(parts[1]);
            if (parts[0].equalsIgnoreCase("Basic")) {
                try {
                    String decoded = new String(java.util.Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8);
                    if (!decoded.isBlank()) {
                        secrets.add(decoded);
                        int split = decoded.indexOf(':');
                        if (split >= 0 && split + 1 < decoded.length()) {
                            secrets.add(decoded.substring(split + 1));
                        }
                    }
                } catch (IllegalArgumentException ignored) {
                    // The encoded token is still checked.
                }
            }
        }
    }

    private static String validatedPath(String raw) {
        URI path = URI.create(raw);
        String decoded = path.getPath();
        if (!raw.startsWith("/") || raw.startsWith("//") || path.getRawAuthority() != null
                || path.getRawQuery() != null || path.getRawFragment() != null
                || AMBIGUOUS_PATH.matcher(raw).find()
                || decoded.codePoints().anyMatch(c -> c == '\\' || Character.isISOControl(c) || c == 0xfffd)) {
            throw new IllegalArgumentException();
        }
        for (String segment : decoded.split("/")) {
            String name = segment.split(";", 2)[0];
            if (name.equals(".") || name.equals("..")) {
                throw new IllegalArgumentException();
            }
        }
        return path.toASCIIString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
