package com.bablsoft.accessflow.netzone.internal.config;

import org.apache.catalina.Engine;
import org.apache.catalina.Server;
import org.apache.catalina.Service;
import org.apache.catalina.valves.RemoteIpValve;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * Puts {@link NetworkZonePeerValve} in front of {@code RemoteIpValve}. Spring Boot adds
 * {@code RemoteIpValve} to the engine before any customizer runs, and Tomcat destroys a valve it
 * removes from a pipeline, so each {@code RemoteIpValve} is replaced by a copy appended after the
 * peer valve. Any other engine valve keeps its instance and now runs ahead of both.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.apache.catalina.startup.Tomcat")
class NetworkZoneTomcatConfiguration {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> networkZonePeerValveCustomizer() {
        return factory -> factory.addServerCustomizers(NetworkZoneTomcatConfiguration::installFirst);
    }

    static void installFirst(Server server) {
        for (Service service : server.findServices()) {
            if (service.getContainer() instanceof Engine engine) {
                installFirst(engine);
            }
        }
    }

    static void installFirst(Engine engine) {
        var pipeline = engine.getPipeline();
        var valves = Arrays.asList(pipeline.getValves());
        if (valves.stream().anyMatch(NetworkZonePeerValve.class::isInstance)) {
            return;
        }
        var remoteIpValves = valves.stream()
                .filter(RemoteIpValve.class::isInstance)
                .map(RemoteIpValve.class::cast)
                .toList();
        remoteIpValves.forEach(pipeline::removeValve);
        pipeline.addValve(new NetworkZonePeerValve());
        remoteIpValves.stream().map(NetworkZoneTomcatConfiguration::copyOf).forEach(pipeline::addValve);
    }

    static RemoteIpValve copyOf(RemoteIpValve source) {
        var copy = new RemoteIpValve();
        copy.setAsyncSupported(source.isAsyncSupported());
        copy.setInternalProxies(source.getInternalProxies());
        copy.setTrustedProxies(source.getTrustedProxies());
        copy.setRemoteIpHeader(source.getRemoteIpHeader());
        copy.setProxiesHeader(source.getProxiesHeader());
        copy.setProtocolHeader(source.getProtocolHeader());
        copy.setProtocolHeaderHttpsValue(source.getProtocolHeaderHttpsValue());
        copy.setHostHeader(source.getHostHeader());
        copy.setPortHeader(source.getPortHeader());
        copy.setChangeLocalName(source.isChangeLocalName());
        copy.setChangeLocalPort(source.isChangeLocalPort());
        copy.setHttpServerPort(source.getHttpServerPort());
        copy.setHttpsServerPort(source.getHttpsServerPort());
        copy.setRequestAttributesEnabled(source.getRequestAttributesEnabled());
        return copy;
    }
}
