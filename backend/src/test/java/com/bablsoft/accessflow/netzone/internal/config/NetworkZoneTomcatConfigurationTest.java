package com.bablsoft.accessflow.netzone.internal.config;

import com.bablsoft.accessflow.netzone.internal.NetworkZoneClientAddress;
import jakarta.servlet.ServletException;
import org.apache.catalina.Valve;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.core.StandardEngine;
import org.apache.catalina.core.StandardServer;
import org.apache.catalina.core.StandardService;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.catalina.valves.ValveBase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneTomcatConfigurationTest {

    @Test
    void theValveGoesInFrontOfRemoteIpValve() {
        var engine = new StandardEngine();
        var remoteIp = new RemoteIpValve();
        remoteIp.setInternalProxies("10\\.0\\.0\\.5");
        remoteIp.setTrustedProxies("10\\.0\\.0\\.6");
        remoteIp.setProtocolHeader("X-Forwarded-Proto");
        remoteIp.setHostHeader("X-Forwarded-Host");
        remoteIp.setPortHeader("X-Forwarded-Port");
        remoteIp.setProxiesHeader("X-Forwarded-By");
        remoteIp.setProtocolHeaderHttpsValue("on");
        remoteIp.setChangeLocalName(true);
        remoteIp.setChangeLocalPort(true);
        remoteIp.setHttpServerPort(8080);
        remoteIp.setHttpsServerPort(8443);
        remoteIp.setRequestAttributesEnabled(false);
        var other = new PassThroughValve();
        engine.getPipeline().addValve(remoteIp);
        engine.getPipeline().addValve(other);
        var server = new StandardServer();
        var service = new StandardService();
        service.setContainer(engine);
        server.addService(service);

        NetworkZoneTomcatConfiguration.installFirst(server);
        NetworkZoneTomcatConfiguration.installFirst(engine);

        var valves = installedValves(engine);
        assertThat(valves.stream().filter(NetworkZonePeerValve.class::isInstance)).as("installed once").hasSize(1);
        assertThat(valves).hasSize(3);
        assertThat(valves.getFirst()).as("a valve that is not RemoteIpValve keeps its instance").isSameAs(other);
        assertThat(valves.get(1)).isInstanceOf(NetworkZonePeerValve.class);
        assertThat(valves.get(2)).isInstanceOf(RemoteIpValve.class).isNotSameAs(remoteIp);
        var copy = (RemoteIpValve) valves.get(2);
        assertThat(copy).extracting(RemoteIpValve::getInternalProxies, RemoteIpValve::getTrustedProxies,
                        RemoteIpValve::getRemoteIpHeader, RemoteIpValve::getProxiesHeader,
                        RemoteIpValve::getProtocolHeader, RemoteIpValve::getProtocolHeaderHttpsValue,
                        RemoteIpValve::getHostHeader, RemoteIpValve::getPortHeader,
                        RemoteIpValve::isChangeLocalName, RemoteIpValve::isChangeLocalPort,
                        RemoteIpValve::getHttpServerPort, RemoteIpValve::getHttpsServerPort,
                        RemoteIpValve::getRequestAttributesEnabled, RemoteIpValve::isAsyncSupported)
                .containsExactly("10\\.0\\.0\\.5", "10\\.0\\.0\\.6", "X-Forwarded-For", "X-Forwarded-By",
                        "X-Forwarded-Proto", "on", "X-Forwarded-Host", "X-Forwarded-Port", true, true, 8080, 8443,
                        false, remoteIp.isAsyncSupported());
    }

    @Test
    void withoutRemoteIpValveThePeerValveIsSimplyAdded() {
        var engine = new StandardEngine();

        NetworkZoneTomcatConfiguration.installFirst(engine);

        assertThat(installedValves(engine)).hasSize(1).hasOnlyElementsOfType(NetworkZonePeerValve.class);
    }

    @Test
    void theCustomizerRegistersAServerCustomizer() {
        var factory = new TomcatServletWebServerFactory();

        new NetworkZoneTomcatConfiguration().networkZonePeerValveCustomizer().customize(factory);

        assertThat(factory.getServerCustomizers()).hasSize(1);
    }

    @Test
    void theValveRecordsTheSocketPeerAndTheHeaderAsReceived() throws Exception {
        var valve = new NetworkZonePeerValve();
        var next = mock(Valve.class);
        valve.setNext(next);
        var request = mock(Request.class);
        var response = mock(Response.class);
        when(request.getPeerAddr()).thenReturn("10.0.0.5");
        when(request.getHeaders(NetworkZoneClientAddress.FORWARDED_FOR))
                .thenReturn(Collections.enumeration(List.of("172.30.0.9", "172.20.0.7")));

        valve.invoke(request, response);

        verify(request).setAttribute(NetworkZoneClientAddress.PEER_ATTRIBUTE, "10.0.0.5");
        verify(request).setAttribute(NetworkZoneClientAddress.FORWARDED_FOR_ATTRIBUTE,
                List.of("172.30.0.9", "172.20.0.7"));
        verify(next).invoke(request, response);
    }

    private static List<Valve> installedValves(StandardEngine engine) {
        var basic = engine.getPipeline().getBasic();
        return Arrays.stream(engine.getPipeline().getValves()).filter(v -> v != basic).toList();
    }

    private static final class PassThroughValve extends ValveBase {
        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            getNext().invoke(request, response);
        }
    }
}
