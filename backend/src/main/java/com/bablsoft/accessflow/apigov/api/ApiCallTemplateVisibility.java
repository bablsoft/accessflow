package com.bablsoft.accessflow.apigov.api;

/**
 * Who may read a saved API call template. {@link #PRIVATE} rows are visible only to the owner;
 * {@link #TEAM} rows to every user in the same organization. Only the owner may ever change or
 * delete a template.
 */
public enum ApiCallTemplateVisibility {
    PRIVATE,
    TEAM
}
