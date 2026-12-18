package com.bablsoft.accessflow.netzone.internal.config;

import com.bablsoft.accessflow.netzone.internal.NetworkZoneClientAddress;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * Records the socket peer and the {@code X-Forwarded-For} values as received. Installed first in the
 * engine pipeline, so {@code RemoteIpValve} — which keeps handling {@code X-Forwarded-Proto} and
 * {@code X-Forwarded-Host} — cannot have consumed the header yet.
 */
final class NetworkZonePeerValve extends ValveBase {

    NetworkZonePeerValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        request.setAttribute(NetworkZoneClientAddress.PEER_ATTRIBUTE, request.getPeerAddr());
        request.setAttribute(NetworkZoneClientAddress.FORWARDED_FOR_ATTRIBUTE,
                List.copyOf(Collections.list(request.getHeaders(NetworkZoneClientAddress.FORWARDED_FOR))));
        getNext().invoke(request, response);
    }
}
