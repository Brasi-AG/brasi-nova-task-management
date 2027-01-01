package de.brasi.nova.taskmanagement.personfirm;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

/** Eigener HTTP-Client und Startpruefung; der ausgeschaltete Abgleich erzeugt keinen Client. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PersonFirmSyncProperties.class)
public class PersonFirmSyncConfig {
  @Bean
  InitializingBean validatePersonFirmSync(final PersonFirmSyncProperties properties) {
    return properties::requireCompleteWhenEnabled;
  }

  @Bean(defaultCandidate = false)
  @Qualifier("personFirmSyncRestTemplate") @ConditionalOnProperty(
      prefix = PersonFirmSyncProperties.PREFIX,
      name = "enabled",
      havingValue = "true")
  RestTemplate personFirmSyncRestTemplate(
      final RestTemplateBuilder builder,
      final PersonFirmSyncProperties properties,
      final PersonFirmTokenProvider tokens) {
    properties.requireCompleteWhenEnabled();
    return builder
        .connectTimeout(properties.connectTimeout())
        .readTimeout(properties.readTimeout())
        .additionalInterceptors(
            (request, body, execution) -> {
              request.getHeaders().setBearerAuth(tokens.accessToken());
              return execution.execute(request, body);
            })
        .build();
  }
}
