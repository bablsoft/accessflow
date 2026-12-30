package com.bablsoft.accessflow.ai.internal;

import com.bablsoft.accessflow.core.api.AiProviderCapabilities;
import com.bablsoft.accessflow.core.api.AiProviderType;

/**
 * Whether an {@code ai_config} row can actually be used to analyze a query. Its callers are
 * {@link AiAnalyzerStrategyHolder}, picking the row to run with,
 * {@code DefaultAiConfigLookupService}, answering the setup-progress checklist, and
 * {@link AiHealthContributor}, reporting a row that cannot run. Before AF-918 the first two each
 * carried a hand-maintained copy of the answer.
 */
final class AiConfigUsability {

    private AiConfigUsability() {
    }

    /**
     * A row is usable when its provider can drive a chat model at all, and either runs keyless
     * (self-hosted Ollama / OpenAI-compatible / local TGI, whose endpoint has a default or is
     * enforced at create time) or has an API key stored.
     */
    static boolean isUsable(AiProviderType provider, String apiKeyCiphertext) {
        if (provider == null || !AiProviderCapabilities.supportsChat(provider)) {
            return false;
        }
        return AiProviderCapabilities.keylessCapable(provider)
                || (apiKeyCiphertext != null && !apiKeyCiphertext.isBlank());
    }
}
