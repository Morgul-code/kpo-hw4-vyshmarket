package ru.hse.vyshmarket.payments;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "vyshmarket.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
class PaymentsScheduling {
}
