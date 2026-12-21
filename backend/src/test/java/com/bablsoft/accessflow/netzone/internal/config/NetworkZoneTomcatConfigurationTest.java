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
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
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

    /**
     * {@code copyOf} hand-copies each property. A setter a later Tomcat adds to RemoteIpValve, with no
     * copy line, would silently reset that property to its default on every request; this fails instead.
     */
    @Test
    void copyOfCopiesEverySetterOfRemoteIpValve() throws ReflectiveOperationException {
        var setters = new ArrayList<Method>();
        for (var method : RemoteIpValve.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers())
                    && method.getName().startsWith("set") && method.getParameterCount() == 1) {
                setters.add(method);
            }
        }
        setters.add(ValveBase.class.getMethod("setAsyncSupported", boolean.class));
        assertThat(setters).hasSizeGreaterThan(10);

        var source = new RemoteIpValve();
        var distinct = 1000;
        for (var setter : setters) {
            var getter = getterFor(setter);
            setter.invoke(source, distinctValue(setter, getter.invoke(source), distinct++));
        }
        var copy = NetworkZoneTomcatConfiguration.copyOf(source);

        for (var setter : setters) {
            var getter = getterFor(setter);
            assertThat(getter.invoke(copy)).as(setter.getName() + " is copied").isEqualTo(getter.invoke(source));
        }
    }

    @Test
    void aCidrProxyListSurvivesTheCopy() {
        var source = new RemoteIpValve();
        source.setInternalProxies("10.0.0.0/8, 192.168.0.0/16");
        source.setTrustedProxies("172.16.0.0/12");

        var copy = NetworkZoneTomcatConfiguration.copyOf(source);

        assertThat(copy.getInternalProxies()).isEqualTo(source.getInternalProxies()).contains("192.168.0.0/16");
        assertThat(copy.getTrustedProxies()).isEqualTo(source.getTrustedProxies()).contains("172.16.0.0/12");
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

    private static Method getterFor(Method setter) {
        var property = setter.getName().substring(3);
        for (var prefix : List.of("get", "is")) {
            try {
                return setter.getDeclaringClass().getMethod(prefix + property);
            } catch (NoSuchMethodException ignored) {
                // try the next prefix
            }
        }
        throw new AssertionError("No getter for " + setter + "; copyOf cannot copy it");
    }

    private static Object distinctValue(Method setter, Object current, int distinct) {
        var type = setter.getParameterTypes()[0];
        if (type == boolean.class) {
            return !((Boolean) current);
        }
        if (type == int.class) {
            return distinct;
        }
        if (type == String.class) {
            return switch (setter.getName()) {
                case "setInternalProxies" -> "10.1.0.0/16";
                case "setTrustedProxies" -> "10.2.0.0/16";
                default -> "X-Value-" + distinct;
            };
        }
        throw new AssertionError("Unexpected setter type on " + setter + "; extend this test and copyOf");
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
