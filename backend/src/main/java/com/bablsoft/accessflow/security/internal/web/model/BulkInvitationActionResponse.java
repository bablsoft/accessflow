package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.security.api.BulkInvitationActionResult;
import com.bablsoft.accessflow.security.api.BulkInvitationActionStatus;

import java.util.List;
import java.util.UUID;

public record BulkInvitationActionResponse(List<Row> results) {

    public record Row(UUID invitationId, BulkInvitationActionStatus status, String errorCode, String error) {

        static Row from(BulkInvitationActionResult result) {
            return new Row(result.invitationId(), result.status(), result.errorCode(), result.error());
        }
    }

    public static BulkInvitationActionResponse from(List<BulkInvitationActionResult> results) {
        return new BulkInvitationActionResponse(results.stream().map(Row::from).toList());
    }
}
