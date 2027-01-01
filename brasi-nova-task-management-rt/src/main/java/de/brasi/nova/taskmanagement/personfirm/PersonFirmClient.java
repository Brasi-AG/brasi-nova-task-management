package de.brasi.nova.taskmanagement.personfirm;

import io.keel.framework.security.liveauthz.EffectivePermissions;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/** Liest nur das KSF-Antwortformat; kein Mirror und keine Beteiligung an Token-Pruefungen. */
@Component
@ConditionalOnProperty(
    prefix = PersonFirmSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class PersonFirmClient {
  private static final String PATH = "/api/v1/security/effective-permissions";
  private static final ParameterizedTypeReference<List<EffectivePermissions>> PAGE =
      new ParameterizedTypeReference<>() {};
  private final RestTemplate template;
  private final PersonFirmSyncProperties properties;

  public PersonFirmClient(
      @Qualifier("personFirmSyncRestTemplate") final RestTemplate template,
      final PersonFirmSyncProperties properties) {
    this.template = template;
    this.properties = properties;
  }

  public List<EffectivePermissions> fetchPage(final int page) {
    final URI uri =
        UriComponentsBuilder.fromUriString(properties.identityBaseUrl())
            .path(PATH)
            .queryParam("page", page)
            .queryParam("size", properties.pageSize())
            .build()
            .encode()
            .toUri();
    try {
      final var response =
          template.exchange(
              RequestEntity.get(uri).accept(MediaType.APPLICATION_JSON).build(), PAGE);
      if (response.getStatusCode().value() != 200)
        throw PersonFirmFetchException.http(response.getStatusCode().value());
      if (response.getBody() == null || response.getBody().size() > properties.pageSize())
        throw new PersonFirmFetchException();
      return response.getBody();
    } catch (final RestClientException failure) {
      throw PersonFirmFetchException.from(failure);
    }
  }

  /** Ausschliesslich HTTP 404 entzieht den gesamten Stand einer fehlenden Person. */
  public Optional<EffectivePermissions> fetchPerson(final UUID person) {
    final URI uri =
        UriComponentsBuilder.fromUriString(properties.identityBaseUrl())
            .path(PATH + "/{person}")
            .buildAndExpand(person)
            .encode()
            .toUri();
    try {
      final var response =
          template.exchange(
              RequestEntity.get(uri).accept(MediaType.APPLICATION_JSON).build(),
              EffectivePermissions.class);
      final var body = response.getBody();
      if (response.getStatusCode().value() != 200)
        throw PersonFirmFetchException.http(response.getStatusCode().value());
      if (body == null || !person.equals(body.userExternalId()))
        throw new PersonFirmFetchException();
      PersonFirmRule.firms(body);
      return Optional.of(body);
    } catch (final RestClientResponseException failure) {
      if (failure.getStatusCode().value() == 404) return Optional.empty();
      throw PersonFirmFetchException.from(failure);
    } catch (final RestClientException failure) {
      throw PersonFirmFetchException.from(failure);
    }
  }
}
