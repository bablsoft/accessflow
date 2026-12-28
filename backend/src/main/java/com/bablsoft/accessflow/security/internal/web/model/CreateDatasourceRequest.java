package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.core.api.BytesCapMissingEstimateAction;
import com.bablsoft.accessflow.core.api.DatasourceEnvironment;
import com.bablsoft.accessflow.core.api.DbType;
import com.bablsoft.accessflow.core.api.SslMode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record CreateDatasourceRequest(
        @NotBlank(message = "{validation.datasource_name.required}")
        @Size(max = 255, message = "{validation.display_name.max}") String name,
        @NotNull(message = "{validation.db_type.required}") DbType dbType,
        @Size(max = 255, message = "{validation.display_name.max}") String host,
        @Min(value = 1, message = "{validation.port.range}")
        @Max(value = 65535, message = "{validation.port.range}") Integer port,
        @Size(max = 255, message = "{validation.display_name.max}") String databaseName,
        // username / password are optional: the search engines (Elasticsearch / OpenSearch) may
        // authenticate with an API key instead. The service enforces "basic creds or api key" per
        // db_type (validateCredentials), the cross-field rule Bean Validation can't express.
        @Size(max = 255, message = "{validation.display_name.max}") String username,
        @Size(max = 4096) String password,
        @NotNull(message = "{validation.ssl_mode.required}") SslMode sslMode,
        @Min(value = 1, message = "{validation.pool_size.range}")
        @Max(value = 200, message = "{validation.pool_size.range}") Integer connectionPoolSize,
        @Min(value = 1, message = "{validation.max_rows.range}")
        @Max(value = 1_000_000, message = "{validation.max_rows.range}") Integer maxRowsPerQuery,
        @Schema(deprecated = true, description = DatasourceResponse.REVIEW_FLAG_DEPRECATED)
        Boolean requireReviewReads,
        @Schema(deprecated = true, description = DatasourceResponse.REVIEW_FLAG_DEPRECATED)
        Boolean requireReviewWrites,
        UUID reviewPlanId,
        Boolean aiAnalysisEnabled,
        UUID aiConfigId,
        Boolean textToSqlEnabled,
        UUID customDriverId,
        @Size(max = 64, message = "{validation.connector_id.length}")
        @Pattern(regexp = "^[a-z0-9][a-z0-9-]*$", message = "{validation.connector_id.format}")
        String connectorId,
        @Size(max = 2048, message = "{validation.jdbc_url.length}")
        @Pattern(regexp = "^jdbc:[a-zA-Z][a-zA-Z0-9+\\-.]*:.+$",
                message = "{validation.jdbc_url.format}") String jdbcUrlOverride,
        @Size(max = 5, message = "{validation.read_replicas.max}")
        List<@Valid ReadReplicaRequest> readReplicas,
        @Size(max = 255, message = "{validation.local_datacenter.max}") String localDatacenter,
        // API key for the search engines (Elasticsearch / OpenSearch); encrypted before persistence.
        @Size(max = 4096, message = "{validation.api_key.max}") String apiKey,
        Boolean resultCacheEnabled,
        @Min(value = 1, message = "{validation.result_cache_ttl.range}")
        @Max(value = 86_400, message = "{validation.result_cache_ttl.range}")
        Integer resultCacheTtlSeconds,
        // Passphrase for an encrypted PKCS#8 private key (Snowflake key-pair auth); encrypted
        // before persistence and never returned.
        @Size(max = 1024, message = "{validation.private_key_passphrase.max}")
        String privateKeyPassphrase,
        // #861: optional; an unset environment resolves to the org-wide default SQL review ruleset.
        DatasourceEnvironment environment,
        // #941: optional bytes-scanned cap; only accepted on BigQuery / Snowflake / Databricks.
        @Min(value = 1, message = "{validation.bytes_cap.min}") Long maxBytesScannedPerQuery,
        BytesCapMissingEstimateAction bytesCapMissingEstimate
) {}
