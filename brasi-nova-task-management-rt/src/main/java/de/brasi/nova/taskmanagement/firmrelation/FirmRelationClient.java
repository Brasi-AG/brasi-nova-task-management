package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.CorporateGroupEdgePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationsPagePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationsPayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.TenantFirmRelationsPayload;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Ruft die Firmenbeziehungen (Dienstleister, Status, Konzern-Kanten) bei application ab (Intake
 * #153, Thema 2). Nutzt den S2S-Zugang des Abteilungs-Abgleichs ({@code divisionSyncRestTemplate},
 * {@link DivisionSyncProperties#applicationBaseUrl()}), keine eigenen Secrets (Entscheid 2).
 *
 * <p>Die URL entsteht aus der Basis-URL und den geprueften UUIDs, nie aus Links einer Antwort.
 * Einzelabruf: 200 {@link FirmRelationFetchResult.Found}, 404 {@link
 * FirmRelationFetchResult.NotFound}. Gesamtabruf eines Mandanten: nur 200 ist ein Ergebnis. Alles
 * andere (401, 403, 5xx, Zeitueberschreitung, I/O) und eine unbrauchbare Antwort (fremde Firma oder
 * fremder Mandant, ohne {@code version} oder {@code status}, ohne Kantenlisten, unvollstaendige
 * Kante) ist eine {@link FirmRelationFetchException}. Eine fehlende Kantenliste ist keine leere:
 * sonst deaktivierte die Projektion alle Kanten der Firma.
 */
@Component
public class FirmRelationClient {

  /** Groesste Seitengroesse des Gesamtabrufs laut application. */
  public static final int MAX_PAGE_SIZE = 1000;

  private static final String FIRM_PATH =
      "/api/v1/application/{tenantId}/masterdata/firm-relations/{firmId}";

  private static final String TENANT_PATH =
      "/api/v1/application/{tenantId}/masterdata/firm-relations";

  private final RestTemplate restTemplate;
  private final DivisionSyncProperties properties;

  /**
   * Konstruktor-Injektion.
   *
   * @param restTemplate {@code divisionSyncRestTemplate} mit Bearer-Interceptor
   * @param properties Konfiguration des Abteilungs-Abgleichs (Basis-URL von application)
   */
  public FirmRelationClient(
      @Qualifier("divisionSyncRestTemplate") final RestTemplate restTemplate,
      final DivisionSyncProperties properties) {
    this.restTemplate = restTemplate;
    this.properties = properties;
  }

  /**
   * Laedt den aktuellen Stand einer Firma.
   *
   * @param tenantUuid Mandanten-UUID, in dem die Firma gefuehrt wird
   * @param firmRef UUID der Firma
   * @return {@link FirmRelationFetchResult.Found} oder {@link FirmRelationFetchResult.NotFound}
   * @throws FirmRelationFetchException bei technischem Fehler oder unbrauchbarer Antwort
   */
  public FirmRelationFetchResult fetchFirm(final UUID tenantUuid, final UUID firmRef) {
    Objects.requireNonNull(tenantUuid, "tenantUuid");
    Objects.requireNonNull(firmRef, "firmRef");
    final URI uri = baseUri().path(FIRM_PATH).buildAndExpand(tenantUuid, firmRef).encode().toUri();
    final String context = "Abruf der Firmenbeziehungen von Firma " + firmRef;
    final FirmRelationsPayload payload;
    try {
      payload = get(uri, FirmRelationsPayload.class, context);
    } catch (final NotFoundSignal notFound) {
      return new FirmRelationFetchResult.NotFound();
    }
    if (!firmRef.equals(payload.firmId())) {
      throw new FirmRelationFetchException(
          context + ": Antwort nennt Firma " + payload.firmId() + ".");
    }
    final FirmRelationStatePayload state = payload.toState();
    requireUsableState(state, context);
    return new FirmRelationFetchResult.Found(state);
  }

  /**
   * Laedt eine Seite des Gesamtabrufs eines Mandanten; Seiten hinter dem Ende sind leer.
   *
   * @param tenantUuid Mandanten-UUID
   * @param page Seitennummer ab 0
   * @param size Seitengroesse von 1 bis {@value #MAX_PAGE_SIZE}
   * @return die gepruefte Seite
   * @throws IllegalArgumentException bei ungueltiger Seitennummer oder Seitengroesse
   * @throws FirmRelationFetchException bei technischem Fehler (auch HTTP 404) oder unbrauchbarer
   *     Antwort
   */
  public TenantFirmRelationsPayload fetchTenantPage(
      final UUID tenantUuid, final int page, final int size) {
    Objects.requireNonNull(tenantUuid, "tenantUuid");
    if (page < 0) {
      throw new IllegalArgumentException("Seitennummer muss mindestens 0 sein: " + page);
    }
    if (size < 1 || size > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException(
          "Seitengroesse muss zwischen 1 und " + MAX_PAGE_SIZE + " liegen: " + size);
    }
    final URI uri =
        baseUri()
            .path(TENANT_PATH)
            .queryParam("page", page)
            .queryParam("size", size)
            .buildAndExpand(tenantUuid)
            .encode()
            .toUri();
    final String context =
        "Gesamtabruf der Firmenbeziehungen von Mandant " + tenantUuid + " (Seite " + page + ")";
    final TenantFirmRelationsPayload payload;
    try {
      payload = get(uri, TenantFirmRelationsPayload.class, context);
    } catch (final NotFoundSignal notFound) {
      // Ein unbekannter Mandant ist kein leerer Mandant: sonst gaelten alle Firmen als geloescht.
      throw new FirmRelationFetchException(context + " fehlgeschlagen: HTTP 404", notFound);
    }
    if (!tenantUuid.equals(payload.tenantId())) {
      throw new FirmRelationFetchException(
          context + ": Antwort nennt Mandant " + payload.tenantId() + ".");
    }
    if (payload.firms() == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne firms.");
    }
    if (payload.page() == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne page.");
    }
    requireUsablePage(payload.page(), page, context);
    for (final FirmRelationStatePayload state : payload.firms()) {
      if (state == null) {
        throw new FirmRelationFetchException(context + ": Antwort mit leerem Eintrag in firms.");
      }
      if (state.firmId() == null) {
        throw new FirmRelationFetchException(context + ": Antwort mit Firma ohne firmId.");
      }
      requireUsableState(state, context + ", Firma " + state.firmId());
    }
    return payload;
  }

  /**
   * Weist eine Seiteninfo ab, auf die der Gesamtabruf nicht bauen kann: ein fehlendes oder
   * negatives Feld, eine andere Seitennummer als angefragt oder keine Seite bei positiver
   * Firmenzahl. Sonst endete der Abruf still zu frueh und der Abgleich gaelte als Erfolg.
   */
  private static void requireUsablePage(
      final FirmRelationsPagePayload info, final int requestedPage, final String context) {
    requireNonNegative(info.number(), "page.number", context);
    requireNonNegative(info.size(), "page.size", context);
    requireNonNegative(info.totalPages(), "page.totalPages", context);
    requireNonNegative(info.totalFirms(), "page.totalFirms", context);
    if (info.number() != requestedPage) {
      throw new FirmRelationFetchException(
          context + ": Antwort nennt Seite " + info.number() + " statt " + requestedPage + ".");
    }
    if (info.totalPages() == 0 && info.totalFirms() > 0) {
      throw new FirmRelationFetchException(
          context + ": Antwort nennt 0 Seiten bei " + info.totalFirms() + " Firmen.");
    }
  }

  private static void requireNonNegative(
      final Integer value, final String field, final String context) {
    if (value == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne " + field + ".");
    }
    if (value < 0) {
      throw new FirmRelationFetchException(context + ": Antwort mit negativem " + field + ".");
    }
  }

  private UriComponentsBuilder baseUri() {
    final String baseUrl = properties.applicationBaseUrl();
    if (baseUrl == null || baseUrl.isBlank()) {
      throw new FirmRelationFetchException(
          "Abruf nicht möglich: " + DivisionSyncProperties.PREFIX + ".application-base-url fehlt.");
    }
    return UriComponentsBuilder.fromUriString(baseUrl);
  }

  /** GET mit JSON; 404 als {@link NotFoundSignal}, sonst nur Status in der Meldung. */
  private <T> T get(final URI uri, final Class<T> type, final String context) {
    final T body;
    try {
      body =
          restTemplate
              .exchange(RequestEntity.get(uri).accept(MediaType.APPLICATION_JSON).build(), type)
              .getBody();
    } catch (final RestClientResponseException e) {
      if (e.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
        throw new NotFoundSignal();
      }
      throw new FirmRelationFetchException(
          context + " fehlgeschlagen: HTTP " + e.getStatusCode().value(), e);
    } catch (final RestClientException e) {
      throw new FirmRelationFetchException(
          context + " fehlgeschlagen (Verbindung oder Antwort).", e);
    }
    if (body == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne Inhalt.");
    }
    return body;
  }

  /**
   * Weist einen Stand ab, den die Projektion nicht sicher verarbeiten kann. Die Meldung nennt nur
   * UUIDs, keine Werte.
   */
  private static void requireUsableState(
      final FirmRelationStatePayload state, final String context) {
    if (state.version() == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne version.");
    }
    if (state.status() == null || state.status().isBlank()) {
      throw new FirmRelationFetchException(context + ": Antwort ohne status.");
    }
    requireUsableEdges(state.asParent(), "asParent", context);
    requireUsableEdges(state.asChild(), "asChild", context);
  }

  private static void requireUsableEdges(
      final List<CorporateGroupEdgePayload> edges, final String field, final String context) {
    if (edges == null) {
      throw new FirmRelationFetchException(context + ": Antwort ohne " + field + ".");
    }
    for (final CorporateGroupEdgePayload edge : edges) {
      if (edge == null) {
        throw new FirmRelationFetchException(
            context + ": Antwort mit leerem Eintrag in " + field + ".");
      }
      if (edge.edgeId() == null
          || edge.version() == null
          || edge.status() == null
          || edge.status().isBlank()
          || edge.parentFirmId() == null
          || edge.childFirmId() == null) {
        throw new FirmRelationFetchException(
            context + ": Antwort mit unvollstaendiger Kante in " + field + ".");
      }
    }
  }

  /** Interne Markierung fuer HTTP 404; verlaesst den Client nie. */
  private static final class NotFoundSignal extends RuntimeException {

    private static final long serialVersionUID = 1L;

    NotFoundSignal() {
      super("HTTP 404", null, false, false);
    }
  }
}
