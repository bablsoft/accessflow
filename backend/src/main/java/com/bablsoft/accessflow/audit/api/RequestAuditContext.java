package com.bablsoft.accessflow.audit.api;

/**
 * IP address and user-agent of the live HTTP request, attached to synchronous audit rows.
 * Controllers receive this as a method parameter resolved by
 * {@code RequestAuditContextArgumentResolver}. {@code ipAddress} is the first
 * {@code X-Forwarded-For} value when that is an IP address literal, so traffic terminated at the
 * ingress is attributed to the real client; otherwise the address of the connection; and
 * {@code null} when neither is an address. It is never any other text.
 */
public record RequestAuditContext(String ipAddress, String userAgent) {
}
