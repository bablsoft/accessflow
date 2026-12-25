package com.bablsoft.accessflow.core.api;

public sealed class DatasourceAdminException extends RuntimeException
        permits DatasourceNotFoundException,
                DatasourceNameAlreadyExistsException,
                DatasourcePermissionAlreadyExistsException,
                DatasourceGroupPermissionAlreadyExistsException,
                DatasourcePermissionNotFoundException,
                DatasourceConnectionTestException,
                IllegalDatasourcePermissionException,
                DeniedColumnsNotSupportedException,
                DeniedShapesNotSupportedException,
                BytesScannedCapNotSupportedException,
                InvalidRowLimitOverrideException,
                MissingAiConfigForDatasourceException,
                TableNotFoundException,
                DatasourceUrlCredentialsException,
                ReplicaPasswordRequiredException,
                DatasourceSecretRequiredException {

    protected DatasourceAdminException(String message) {
        super(message);
    }
}
