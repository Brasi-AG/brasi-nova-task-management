package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.FirmSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.State;
import java.net.URI;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Nutzt den HTTP-Client und OAuth-Zugang des Abteilungs-Abgleichs. HTTP laeuft vor Schreibungen.
 */
@Component
public class MasterDataClient {

  private final RestTemplate template;
  private final DivisionSyncProperties properties;

  public MasterDataClient(
      @Qualifier("divisionSyncRestTemplate") final RestTemplate template,
      final DivisionSyncProperties properties) {
    this.template = template;
    this.properties = properties;
  }

  /** Akzeptiert auch inaktive Firmen, sofern die Antwort vollstaendig und passend ist. */
  public FirmSnapshot fetchFirm(final UUID tenantRef, final UUID sourceRef) {
    final FirmSnapshot snapshot = fetch(tenantRef, sourceRef, "firms", FirmSnapshot.class);
    requireIdentity(sourceRef, snapshot.id(), snapshot.state());
    requireText(snapshot.name(), 255);
    requireOptionalText(snapshot.shortName(), 255);
    requireOptionalText(snapshot.abbreviation(), 255);
    return snapshot;
  }

  /** Leere oder fehlende Pflichtfelder sind kein Anlass, einen Stammsatz zu ueberschreiben. */
  public EmployeeSnapshot fetchEmployee(final UUID tenantRef, final UUID sourceRef) {
    final EmployeeSnapshot snapshot =
        fetch(tenantRef, sourceRef, "employees", EmployeeSnapshot.class);
    requireIdentity(sourceRef, snapshot.id(), snapshot.state());
    requireText(snapshot.name(), 255);
    requireOptionalText(snapshot.firstName(), 255);
    requireText(snapshot.loginName(), 255);
    requireText(snapshot.fullName(), 255);
    return snapshot;
  }

  private <T> T fetch(
      final UUID tenantRef, final UUID sourceRef, final String resource, final Class<T> type) {
    Objects.requireNonNull(tenantRef, "tenantRef");
    Objects.requireNonNull(sourceRef, "sourceRef");
    if (properties.applicationBaseUrl() == null || properties.applicationBaseUrl().isBlank()) {
      throw new MasterDataFetchException("MISSING_BASE_URL");
    }
    final URI uri =
        UriComponentsBuilder.fromUriString(properties.applicationBaseUrl())
            .path("/api/v1/application/{tenantId}/masterdata/" + resource + "/{id}")
            .buildAndExpand(tenantRef, sourceRef)
            .encode()
            .toUri();
    final ResponseEntity<T> response;
    try {
      response =
          template.exchange(
              RequestEntity.get(uri).accept(MediaType.APPLICATION_JSON).build(), type);
    } catch (final RestClientResponseException e) {
      throw new MasterDataFetchException("HTTP_" + e.getStatusCode().value());
    } catch (final RestClientException e) {
      throw new MasterDataFetchException("TRANSPORT_ERROR");
    }
    if (response.getStatusCode().value() != 200) {
      throw new MasterDataFetchException("HTTP_" + response.getStatusCode().value());
    }
    if (response.getBody() == null) {
      throw new MasterDataFetchException("INVALID_PAYLOAD");
    }
    return response.getBody();
  }

  private static void requireIdentity(final UUID expected, final UUID actual, final State state) {
    if (!expected.equals(actual) || state == null || state.key() == null) {
      throw new MasterDataFetchException("INVALID_PAYLOAD");
    }
    try {
      state.entityState();
    } catch (final IllegalArgumentException e) {
      throw new MasterDataFetchException("INVALID_PAYLOAD");
    }
  }

  private static void requireText(final String text, final int length) {
    if (text == null || text.isBlank() || text.length() > length) {
      throw new MasterDataFetchException("INVALID_PAYLOAD");
    }
  }

  private static void requireOptionalText(final String text, final int length) {
    if (text != null && text.length() > length) {
      throw new MasterDataFetchException("INVALID_PAYLOAD");
    }
  }
}
