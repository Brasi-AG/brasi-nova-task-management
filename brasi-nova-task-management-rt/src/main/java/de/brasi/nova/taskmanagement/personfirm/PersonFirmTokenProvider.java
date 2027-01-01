package de.brasi.nova.taskmanagement.personfirm;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

/** Eigener OAuth-Token-Cache; keine Mitnutzung des Abteilungs-Zugangs. */
@Component
@ConditionalOnProperty(
    prefix = PersonFirmSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class PersonFirmTokenProvider {
  private final PersonFirmSyncProperties properties;
  private final RestTemplate template;
  private final Clock clock;
  private String token;
  private Instant renewAt;

  @Autowired
  public PersonFirmTokenProvider(
      final PersonFirmSyncProperties properties, final RestTemplateBuilder builder) {
    properties.requireCompleteWhenEnabled();
    this.properties = properties;
    this.template =
        builder
            .connectTimeout(properties.connectTimeout())
            .readTimeout(properties.readTimeout())
            .build();
    this.clock = Clock.systemUTC();
  }

  PersonFirmTokenProvider(
      final PersonFirmSyncProperties properties, final RestTemplate template, final Clock clock) {
    this.properties = properties;
    this.template = template;
    this.clock = clock;
  }

  public synchronized String accessToken() {
    final Instant now = clock.instant();
    if (token != null && now.isBefore(renewAt)) return token;
    final var oauth = properties.oauth2();
    final var headers = new HttpHeaders();
    headers.setBasicAuth(oauth.clientId(), oauth.clientSecret(), StandardCharsets.UTF_8);
    headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
    headers.setAccept(List.of(MediaType.APPLICATION_JSON));
    final var form = new LinkedMultiValueMap<String, String>();
    form.add("grant_type", "client_credentials");
    form.add("scope", oauth.scope());
    try {
      final var response =
          template.postForEntity(
              oauth.tokenUrl(), new HttpEntity<>(form, headers), TokenResponse.class);
      final var body = response.getBody();
      if (response.getStatusCode().value() != 200
          || body == null
          || body.accessToken() == null
          || body.accessToken().isBlank()
          || body.expiresIn() <= 0) {
        throw new PersonFirmFetchException(PersonFirmFetchException.Kind.TOKEN);
      }
      token = body.accessToken();
      renewAt = now.plusSeconds(body.expiresIn()).minusSeconds(30);
      return token;
    } catch (final RestClientException failure) {
      throw PersonFirmFetchException.token(failure);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record TokenResponse(
      @JsonProperty("access_token") String accessToken,
      @JsonProperty("expires_in") long expiresIn) {
    @Override
    public String toString() {
      return "TokenResponse[geschuetzt]";
    }
  }
}
