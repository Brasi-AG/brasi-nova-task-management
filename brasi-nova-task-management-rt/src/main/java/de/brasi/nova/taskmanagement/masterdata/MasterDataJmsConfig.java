package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import jakarta.jms.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.annotation.EnableJms;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;

/** Resolver-Queues teilen den Verbraucher task-management; der eigene Schalter startet sie. */
@Configuration(proxyBeanMethods = false)
@EnableJms
@ConditionalOnProperty(
    prefix = "task-management.master-data-sync",
    name = "enabled",
    havingValue = "true")
public class MasterDataJmsConfig {

  @Bean
  public DefaultJmsListenerContainerFactory masterDataListenerFactory(
      final ConnectionFactory connectionFactory,
      final DivisionSyncProperties properties,
      @Value("${ksf.event.profile:}") final String profile) {
    properties.requireConnectionSettings(profile);
    final DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
    factory.setConnectionFactory(connectionFactory);
    factory.setPubSubDomain(false);
    factory.setSessionTransacted(true);
    factory.setConcurrency("1");
    factory.setAutoStartup(true);
    return factory;
  }
}
