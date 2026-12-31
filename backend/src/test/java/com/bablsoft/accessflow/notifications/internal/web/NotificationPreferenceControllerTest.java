package com.bablsoft.accessflow.notifications.internal.web;

import com.bablsoft.accessflow.core.api.UserRoleType;
import com.bablsoft.accessflow.notifications.api.NotificationCategory;
import com.bablsoft.accessflow.notifications.api.NotificationCategoryPreferenceView;
import com.bablsoft.accessflow.notifications.api.NotificationEmailMode;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceConcurrentUpdateException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceInvalidException;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceService;
import com.bablsoft.accessflow.notifications.api.NotificationPreferenceView;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand;
import com.bablsoft.accessflow.notifications.api.UpdateNotificationPreferencesCommand.CategoryPreference;
import com.bablsoft.accessflow.security.api.JwtClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MethodArgumentNotValidException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class NotificationPreferenceControllerTest {

    private static final String URI = "/api/v1/me/notification-preferences";
    private static final String CATEGORY = """
            {"category":"MY_REQUESTS","in_app":true,"email_mode":"DAILY_DIGEST","push":false,"slack_dm":true}""";

    @Mock NotificationPreferenceService service;
    @Mock MessageSource messageSource;

    private final UUID organizationId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lenient().when(messageSource.getMessage(anyString(), any(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        var mapper = JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
                .build();
        mockMvc = MockMvcBuilders.standaloneSetup(new NotificationPreferenceController(service))
                .setControllerAdvice(new NotificationsExceptionHandler(messageSource))
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                .build();
    }

    @Test
    void getReturnsTheCallersPreferences() throws Exception {
        when(service.get(organizationId, userId)).thenReturn(
                view("Europe/Berlin", LocalTime.of(22, 0), LocalTime.of(7, 0)));

        mockMvc.perform(get(URI).principal(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timezone").value("Europe/Berlin"))
                .andExpect(jsonPath("$.quiet_hours.start").value("22:00"))
                .andExpect(jsonPath("$.quiet_hours.end").value("07:00"))
                .andExpect(jsonPath("$.digest_hour").value(17))
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.slack_dm_available").value(false))
                .andExpect(jsonPath("$.categories.length()").value(1))
                .andExpect(jsonPath("$.categories[0].category").value("SECURITY_ALERTS"))
                .andExpect(jsonPath("$.categories[0].in_app").value(true))
                .andExpect(jsonPath("$.categories[0].email_mode").value("IMMEDIATE"))
                .andExpect(jsonPath("$.categories[0].push").value(false))
                .andExpect(jsonPath("$.categories[0].slack_dm").value(true))
                .andExpect(jsonPath("$.categories[0].locked").value(true))
                .andExpect(jsonPath("$.categories[0].digestible").value(false))
                .andExpect(jsonPath("$.categories[0].push_supported").value(true));
    }

    @Test
    void withoutQuietHoursThereIsNoWindow() throws Exception {
        when(service.get(organizationId, userId)).thenReturn(view(null, null, null));

        mockMvc.perform(get(URI).principal(caller()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.timezone").isEmpty())
                .andExpect(jsonPath("$.quiet_hours").isEmpty());
    }

    @Test
    void putPassesTheCallersIdsWhateverTheBodySays() throws Exception {
        when(service.update(any(), any(), any())).thenReturn(view(null, null, null));

        send("""
                {"user_id":"%s","timezone":"Europe/Berlin","quiet_hours":{"start":"22:00","end":"07:00"},
                 "digest_hour":17,"version":2,"categories":[%s]}""".formatted(UUID.randomUUID(), CATEGORY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3));

        verify(service).update(organizationId, userId, new UpdateNotificationPreferencesCommand(
                "Europe/Berlin", LocalTime.of(22, 0), LocalTime.of(7, 0), 17, 2,
                List.of(new CategoryPreference(NotificationCategory.MY_REQUESTS, true,
                        NotificationEmailMode.DAILY_DIGEST, false, true))));
    }

    @Test
    void putWithoutOptionalFieldsClearsThem() throws Exception {
        when(service.update(any(), any(), any())).thenReturn(view(null, null, null));

        send(body("0", "")).andExpect(status().isOk());

        verify(service).update(organizationId, userId,
                new UpdateNotificationPreferencesCommand(null, null, null, 0, 0, List.of()));
    }

    static Stream<Arguments> constraintViolations() {
        var tooMany = String.join(",", Collections.nCopies(7, CATEGORY));
        return Stream.of(
                arguments(body("null", ""), "digestHour", "digest_hour.required"),
                arguments(body("-1", ""), "digestHour", "digest_hour.range"),
                arguments(body("24", ""), "digestHour", "digest_hour.range"),
                arguments(with("\"timezone\":\"" + "a".repeat(65) + "\""), "timezone", "timezone.size"),
                arguments(with("\"quiet_hours\":{\"end\":\"07:00\"}"), "quietHours.start",
                        "quiet_hours_start.required"),
                arguments(with("\"quiet_hours\":{\"start\":\"22:00\"}"), "quietHours.end",
                        "quiet_hours_end.required"),
                arguments("{\"digest_hour\":8,\"version\":0}", "categories", "categories.required"),
                arguments(body("8", tooMany), "categories", "categories.size"),
                arguments(body("8", "null"), "categories[0]", "category.required"),
                arguments(body("8", CATEGORY.replace("\"MY_REQUESTS\"", "null")), "categories[0].category",
                        "category.required"),
                arguments(body("8", CATEGORY.replace("\"DAILY_DIGEST\"", "null")), "categories[0].emailMode",
                        "email_mode.required"));
    }

    @ParameterizedTest
    @MethodSource("constraintViolations")
    void aBrokenConstraintIsA400(String body, String field, String key) throws Exception {
        var refused = send(body).andExpect(status().isBadRequest()).andReturn().getResolvedException();

        assertThat(refused).isInstanceOfSatisfying(MethodArgumentNotValidException.class, ex ->
                assertThat(ex.getBindingResult().getFieldErrors()).singleElement().satisfies(error -> {
                    assertThat(error.getField()).startsWith(field);
                    assertThat(error.getDefaultMessage())
                            .isEqualTo("{validation.notification_preferences." + key + "}");
                }));
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"in_app", "push", "slack_dm"})
    void aMissingBooleanIsA400(String field) throws Exception {
        send(body("8", CATEGORY.replaceAll(",\"" + field + "\":(true|false)", "")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"digest_hour\":8,\"categories\":[]}",
            "{\"digest_hour\":8,\"version\":0,\"categories\":[],\"quiet_hours\":{\"start\":\"25:00\",\"end\":\"07:00\"}}",
            "{\"digest_hour\":8,\"version\":0,\"categories\":[],\"quiet_hours\":{\"start\":\"22:00:30\",\"end\":\"07:00\"}}",
            "{\"digest_hour\":8,\"version\":0,\"categories\":[{\"category\":\"OTHER\",\"in_app\":true,"
                    + "\"email_mode\":\"OFF\",\"push\":true,\"slack_dm\":false}]}"})
    void anUnreadableBodyIsA400(String body) throws Exception {
        send(body).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void aBrokenRuleIsA422WithItsReason() throws Exception {
        when(service.update(any(), any(), any())).thenThrow(new NotificationPreferenceInvalidException(
                NotificationPreferenceInvalidException.Reason.LOCKED_CATEGORY));

        send(body("8", CATEGORY))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error").value("NOTIFICATION_PREFERENCES_INVALID"))
                .andExpect(jsonPath("$.reason").value("locked_category"))
                .andExpect(jsonPath("$.detail").value("error.notification_preferences.locked_category"));
    }

    @Test
    void aStaleVersionIsA409() throws Exception {
        when(service.update(any(), any(), any()))
                .thenThrow(new NotificationPreferenceConcurrentUpdateException());

        send(body("8", CATEGORY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("NOTIFICATION_PREFERENCES_CONCURRENT_UPDATE"));
    }

    private ResultActions send(String body) throws Exception {
        return mockMvc.perform(put(URI).principal(caller())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(String digestHour, String categories) {
        return "{\"digest_hour\":" + digestHour + ",\"version\":0,\"categories\":[" + categories + "]}";
    }

    private static String with(String field) {
        return "{\"digest_hour\":8,\"version\":0,\"categories\":[]," + field + "}";
    }

    private UsernamePasswordAuthenticationToken caller() {
        return new UsernamePasswordAuthenticationToken(
                JwtClaims.forSystemRole(userId, "user@example.com", UserRoleType.READONLY, organizationId),
                "n/a", List.of());
    }

    private static NotificationPreferenceView view(String timezone, LocalTime start, LocalTime end) {
        return new NotificationPreferenceView(timezone, start, end, 17, 3, false,
                List.of(new NotificationCategoryPreferenceView(NotificationCategory.SECURITY_ALERTS, true,
                        NotificationEmailMode.IMMEDIATE, false, true, true, false, true)));
    }
}
