package com.bablsoft.accessflow.notifications.internal.config;

import com.slack.api.Slack;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({NotificationsProperties.class, SlackProperties.class,
        PushProperties.class, TicketingProperties.class})
public class NotificationsConfiguration {

    public static final String NO_REDIRECT_REST_CLIENT = "noRedirectNotificationsRestClient";

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);

    // @Primary so the notification strategies' by-type RestClient injection keeps resolving now
    // that other modules (ai: langfuseRestClient) also define a RestClient bean.
    @Bean
    @Primary
    RestClient notificationsRestClient() {
        return RestClient.create();
    }

    /**
     * HTTP client for the channels that post to an admin-supplied URL behind the outbound target
     * guard (#1332) — webhook, ServiceNow, Jira. It never follows a redirect: the guard checked the
     * configured host, and a 3xx could bounce the delivery to an address it would have refused.
     */
    @Bean(NO_REDIRECT_REST_CLIENT)
    RestClient noRedirectNotificationsRestClient() {
        return noRedirectRestClient();
    }

    /** Bounded by timeouts so a receiver that accepts the connection and never answers cannot hang a delivery. */
    public static RestClient noRedirectRestClient() {
        var httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        var factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder().requestFactory(factory).build();
    }

    @Bean
    TaskScheduler notificationsTaskScheduler() {
        var scheduler = new SimpleAsyncTaskScheduler();
        scheduler.setVirtualThreads(true);
        scheduler.setThreadNamePrefix("accessflow-notifications-");
        return scheduler;
    }

    @Bean
    Slack slack() {
        return Slack.getInstance();
    }
}
