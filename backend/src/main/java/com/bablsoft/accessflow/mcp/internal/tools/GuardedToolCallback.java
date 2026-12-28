package com.bablsoft.accessflow.mcp.internal.tools;

import com.bablsoft.accessflow.mcp.internal.tools.dto.McpToolError;
import com.bablsoft.accessflow.serviceaccounts.api.McpToolName;
import com.bablsoft.accessflow.serviceaccounts.api.OnBehalfOfPrincipalService;
import com.bablsoft.accessflow.serviceaccounts.api.ServiceAccountToolPolicyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import tools.jackson.databind.ObjectMapper;

/**
 * Enforces a service account's MCP tool allow-list at invocation (#872). Wraps every callback the
 * {@code MethodToolCallbackProvider} emits, so a tool added later is covered by construction and —
 * because the policy denies a name outside the {@code McpToolName} catalog — defaults closed.
 *
 * <p>The caller is read from the {@code SecurityContext}. That is safe because the stateless MCP
 * auto-configuration sets {@code immediateExecution(true)} whenever it runs in a servlet
 * environment: the tool body runs inline on the request thread, the same property
 * {@link McpCurrentUser} already relies on. {@code McpToolAllowListIntegrationTest} pins it.
 *
 * <p>A denial by this guard is <em>returned</em> as the documented {@code { code, message }} shape
 * rather than thrown, so the client sees a normal tool result. An exception from the tool is mapped
 * to the same shape by {@link McpToolErrorMapper} but <em>thrown</em>, which keeps
 * {@code isError: true} on the result. {@code tools/list} is deliberately untouched — the SDK's stateless
 * list handler ignores the transport context, so every caller still sees every tool.
 *
 * <p>Second guard (#874): {@code /mcp} multiplexes every tool through one endpoint, so the
 * on-behalf-of filter cannot tell a submission from a vote. It parks the principal for the
 * request; here, {@code review_query} — the one decision tool — is refused whenever a principal
 * is present. An agent may act <em>for</em> a human when it submits; it may never vote as one.
 */
public final class GuardedToolCallback implements ToolCallback {

    private static final Logger log = LoggerFactory.getLogger(GuardedToolCallback.class);
    static final String DENIAL_MESSAGE_KEY = "error.mcp.tool_not_allowed";
    static final String ON_BEHALF_OF_DENIAL_MESSAGE_KEY = "error.mcp.tool_on_behalf_of_forbidden";

    private final ToolCallback delegate;
    private final ServiceAccountToolPolicyService policy;
    private final McpCurrentUser currentUser;
    private final OnBehalfOfPrincipalService onBehalfOfPrincipalService;
    private final McpToolErrorMapper errorMapper;
    private final MessageSource messageSource;
    private final ObjectMapper objectMapper;

    public GuardedToolCallback(ToolCallback delegate,
                               ServiceAccountToolPolicyService policy,
                               McpCurrentUser currentUser,
                               OnBehalfOfPrincipalService onBehalfOfPrincipalService,
                               McpToolErrorMapper errorMapper,
                               MessageSource messageSource,
                               ObjectMapper objectMapper) {
        this.delegate = delegate;
        this.policy = policy;
        this.currentUser = currentUser;
        this.onBehalfOfPrincipalService = onBehalfOfPrincipalService;
        this.errorMapper = errorMapper;
        this.messageSource = messageSource;
        this.objectMapper = objectMapper;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        var toolName = delegate.getToolDefinition().name();
        try {
            return guardedCall(toolName, toolInput, toolContext);
        } catch (RuntimeException ex) {
            // The MCP counterpart of the REST catch-all handler: past this point Spring AI would
            // send the raw exception message to the client.
            throw new McpToolFailedException(
                    objectMapper.writeValueAsString(errorMapper.map(toolName, ex)), ex);
        }
    }

    private String guardedCall(String toolName, String toolInput, ToolContext toolContext) {
        var userId = currentUser.userId();
        if (!policy.isAllowed(userId, toolName)) {
            log.debug("MCP tool {} denied for user {} by allow-list", toolName, userId);
            var message = messageSource.getMessage(DENIAL_MESSAGE_KEY, new Object[] {toolName},
                    LocaleContextHolder.getLocale());
            return objectMapper.writeValueAsString(McpToolError.permissionDenied(message));
        }
        if (McpToolName.REVIEW_QUERY.toolName().equals(toolName)
                && onBehalfOfPrincipalService.current().isPresent()) {
            log.debug("MCP tool {} denied for user {}: on-behalf-of principal present", toolName, userId);
            var message = messageSource.getMessage(ON_BEHALF_OF_DENIAL_MESSAGE_KEY, null,
                    LocaleContextHolder.getLocale());
            return objectMapper.writeValueAsString(McpToolError.permissionDenied(message));
        }
        return delegate.call(toolInput, toolContext);
    }
}
