package tech.kayys.numou.support.application.email.webhook;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable allow-list of provider integrations supplied by the host application.
 * Provider identifiers are exact, case-sensitive configuration keys, never tenants.
 */
public final class EmailWebhookProviderRegistry {
    private final Map<String, EmailWebhookProvider> providers;

    public EmailWebhookProviderRegistry(Collection<EmailWebhookProvider> configuredProviders) {
        Objects.requireNonNull(configuredProviders, "configuredProviders cannot be null");
        Map<String, EmailWebhookProvider> indexed = new LinkedHashMap<>();
        for (EmailWebhookProvider provider : configuredProviders) {
            Objects.requireNonNull(provider, "configured provider cannot be null");
            EmailWebhookProvider previous = indexed.putIfAbsent(provider.providerId(), provider);
            if (previous != null) {
                throw new IllegalArgumentException("Duplicate email webhook provider: " + provider.providerId());
            }
        }
        if (indexed.isEmpty()) {
            throw new IllegalArgumentException("At least one email webhook provider must be configured");
        }
        this.providers = Map.copyOf(indexed);
    }

    public EmailWebhookProvider require(String providerId) {
        EmailWebhookProvider provider = providers.get(providerId);
        if (provider == null) {
            throw new InvalidEmailWebhookException("Unknown email webhook provider");
        }
        return provider;
    }

    public Set<String> providerIds() {
        return providers.keySet();
    }
}
