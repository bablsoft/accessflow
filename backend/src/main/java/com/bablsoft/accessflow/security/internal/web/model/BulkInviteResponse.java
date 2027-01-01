package com.bablsoft.accessflow.security.internal.web.model;

import com.bablsoft.accessflow.security.api.BulkInviteRowResult;
import com.bablsoft.accessflow.security.api.BulkInviteRowStatus;

import java.util.List;
import java.util.UUID;

public record BulkInviteResponse(List<Row> results) {

    public record Row(String email, BulkInviteRowStatus status, UUID invitationId, String errorCode,
                      String error) {

        static Row from(BulkInviteRowResult result) {
            return new Row(result.email(), result.status(), result.invitationId(), result.errorCode(),
                    result.error());
        }
    }

    public static BulkInviteResponse from(List<BulkInviteRowResult> results) {
        return new BulkInviteResponse(results.stream().map(Row::from).toList());
    }
}
