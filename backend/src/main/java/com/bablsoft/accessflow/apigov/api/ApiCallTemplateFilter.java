package com.bablsoft.accessflow.apigov.api;

import java.util.UUID;

/**
 * Optional filters for the template list; null means "no filter on this dimension".
 * {@link ApiCallTemplateService#list} applies the visibility rules on top.
 */
public record ApiCallTemplateFilter(
        UUID connectorId,
        String tag,
        ApiCallTemplateVisibility visibility,
        String search) {
}
