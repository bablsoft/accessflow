package com.bablsoft.accessflow.apigov.api;

/**
 * How an {@link ApiCallTemplateVersionView} snapshot came to be: the template was created, its
 * content changed, or it was rolled back to an earlier version (which writes a new version rather
 * than deleting any).
 */
public enum ApiCallTemplateChangeType {
    CREATED,
    UPDATED,
    RESTORED
}
