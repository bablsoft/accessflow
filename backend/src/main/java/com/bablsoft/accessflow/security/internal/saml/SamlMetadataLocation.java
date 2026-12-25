package com.bablsoft.accessflow.security.internal.saml;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * The IdP metadata location is handed to Spring's resource loader, which also reads
 * {@code file:} and {@code classpath:} locations and treats a bare path as a classpath resource.
 * Only an http(s) URL with a host is a metadata location.
 */
public final class SamlMetadataLocation {

    private SamlMetadataLocation() {
    }

    public static boolean isHttpUrl(String location) {
        if (location == null || location.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = new URI(location.trim());
        } catch (URISyntaxException ex) {
            return false;
        }
        var scheme = uri.getScheme();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && uri.getHost() != null && !uri.getHost().isBlank();
    }
}
