package com.invariant.execution;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.EntityTag;
import com.invariant.project.ProjectService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;

/** Owns project-scoped provider settings while keeping API keys write-only. */
@Service
class DiagnosisProviderSettingsService {
    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final DiagnosisSecretCipher cipher;
    private final Set<String> allowedHosts;

    DiagnosisProviderSettingsService(JdbcClient jdbc, ProjectService projects, DiagnosisSecretCipher cipher,
            @Value("${invariant.diagnosis.allowed-hosts:api.groq.com,api.openai.com}") String hosts) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.cipher = cipher;
        this.allowedHosts = Arrays.stream(hosts.split(",")).map(String::strip).filter(value -> !value.isEmpty())
                .map(value -> value.toLowerCase(Locale.ROOT)).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    record View(UUID projectId, String providerName, String endpointUrl, String model, boolean apiKeyConfigured,
                boolean encryptionAvailable, List<String> allowedHosts, long version) {
        String etag() {
            return EntityTag.of(projectId, version);
        }
    }

    record Credentials(String providerName, URI endpoint, String model, String apiKey) {
        @Override
        public String toString() {
            return "Credentials[providerName=" + providerName + ", endpoint=" + endpoint + ", model=" + model
                    + ", apiKey=[REDACTED]]";
        }
    }
    private record Row(String providerName, String endpointUrl, String model, byte[] nonce, byte[] ciphertext,
                       long version, OffsetDateTime updatedAt) {}

    View read(UUID projectId) {
        projects.read(projectId);
        Row row = row(projectId);
        return view(projectId, row);
    }

    @Transactional
    View save(UUID projectId, String ifMatch, JsonNode input) {
        projects.lock(projectId);
        Row previous = row(projectId);
        EntityTag.require(ifMatch, EntityTag.of(projectId, previous == null ? 0 : previous.version()));
        ApiInput.object(input, "", "providerName", "endpointUrl", "model", "apiKey", "clearApiKey");

        String name = required(input, "providerName", 80);
        String endpoint = endpoint(input);
        String model = required(input, "model", 160);
        boolean clearKey = input.has("clearApiKey") && ApiInput.flag(input.path("clearApiKey"), "/clearApiKey");
        if (clearKey && input.has("apiKey")) {
            throw ApiError.invalid("/apiKey", "CANNOT_SET_AND_CLEAR_KEY");
        }
        byte[] nonce = previous == null ? null : previous.nonce();
        byte[] encrypted = previous == null ? null : previous.ciphertext();
        if (input.has("apiKey")) {
            String apiKey = required(input, "apiKey", 4096);
            if (!cipher.configured()) {
                throw new ApiError(503, "LLM_SECRET_STORAGE_UNAVAILABLE",
                        "Configure a valid server-side LLM encryption key before saving provider credentials.");
            }
            var protectedValue = cipher.encrypt(apiKey);
            nonce = protectedValue.nonce();
            encrypted = protectedValue.ciphertext();
        } else if (clearKey) {
            nonce = null;
            encrypted = null;
        } else if (previous == null || !previous.endpointUrl().equals(endpoint)) {
            throw ApiError.invalid("/apiKey", "API_KEY_REQUIRED_FOR_ENDPOINT_CHANGE");
        }

        long version = previous == null ? 1 : previous.version() + 1;
        jdbc.sql("""
                INSERT INTO invariant.project_llm_settings
                    (project_id,provider_name,endpoint_url,model,api_key_nonce,api_key_ciphertext,row_version,updated_at)
                VALUES (:project,:name,:endpoint,:model,:nonce,:ciphertext,:version,clock_timestamp())
                ON CONFLICT (project_id) DO UPDATE SET provider_name=EXCLUDED.provider_name,
                    endpoint_url=EXCLUDED.endpoint_url,model=EXCLUDED.model,api_key_nonce=EXCLUDED.api_key_nonce,
                    api_key_ciphertext=EXCLUDED.api_key_ciphertext,row_version=EXCLUDED.row_version,
                    updated_at=EXCLUDED.updated_at
                """).param("project", projectId).param("name", name).param("endpoint", endpoint)
                .param("model", model).param("nonce", nonce).param("ciphertext", encrypted).param("version", version).update();
        return view(projectId, row(projectId));
    }

    Credentials credentials(UUID projectId) {
        Row row = row(projectId);
        if (row == null || row.ciphertext() == null) {
            return null;
        }
        return new Credentials(row.providerName(), URI.create(row.endpointUrl()), row.model(),
                cipher.decrypt(row.ciphertext(), row.nonce()));
    }

    private Row row(UUID projectId) {
        return jdbc.sql("""
                SELECT provider_name,endpoint_url,model,api_key_nonce,api_key_ciphertext,row_version,updated_at
                FROM invariant.project_llm_settings WHERE project_id=:project
                """).param("project", projectId).query(DiagnosisProviderSettingsService::map).optional().orElse(null);
    }

    private View view(UUID projectId, Row row) {
        return new View(projectId, row == null ? "" : row.providerName(), row == null ? "" : row.endpointUrl(),
                row == null ? "" : row.model(), row != null && row.ciphertext() != null, cipher.configured(),
                allowedHosts.stream().sorted().toList(), row == null ? 0 : row.version());
    }

    private String endpoint(JsonNode input) {
        String value = required(input, "endpointUrl", 2048);
        try {
            URI uri = URI.create(value).normalize();
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                    || uri.getQuery() != null || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                    || !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
                throw ApiError.invalid("/endpointUrl", "PROVIDER_ENDPOINT_NOT_ALLOWED");
            }
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            return new URI("https", null, host.toLowerCase(Locale.ROOT), -1, path, null, null).toString();
        } catch (IllegalArgumentException | java.net.URISyntaxException failure) {
            throw ApiError.invalid("/endpointUrl", "INVALID_PROVIDER_ENDPOINT");
        }
    }

    private static String required(JsonNode input, String field, int max) {
        String path = "/" + field;
        String value = ApiInput.text(input.path(field), path, true).strip();
        if (value.length() > max) {
            throw ApiError.invalid(path, "VALUE_TOO_LONG");
        }
        return value;
    }

    private static Row map(ResultSet row, int index) throws SQLException {
        return new Row(row.getString("provider_name"), row.getString("endpoint_url"), row.getString("model"),
                row.getBytes("api_key_nonce"), row.getBytes("api_key_ciphertext"), row.getLong("row_version"),
                row.getObject("updated_at", OffsetDateTime.class));
    }
}
