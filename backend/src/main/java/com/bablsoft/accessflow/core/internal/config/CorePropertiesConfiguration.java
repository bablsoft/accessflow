package com.bablsoft.accessflow.core.internal.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({EncryptionProperties.class, SecretsProperties.class,
        ReviewDelegationProperties.class, PolicySimulationProperties.class,
        DataBudgetProperties.class, ManualNudgeProperties.class})
class CorePropertiesConfiguration {
}
