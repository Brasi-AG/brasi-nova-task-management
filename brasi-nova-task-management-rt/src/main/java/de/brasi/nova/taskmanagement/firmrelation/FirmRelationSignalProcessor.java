package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.division.TaskEventReceiptStore;
import de.brasi.nova.taskmanagement.entity.TaskFirmRelation;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationsPagePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.TenantFirmRelationsPayload;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.FirmTenantRow;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verarbeitet ein geprueftes Firmenbeziehungs-Signal (Intake #153, Thema 2): aktuellen Stand bei
 * application laden und mit Quittung in die read-only Verbund-Projektion uebernehmen.
 *
 * <p>Ablauf (Vorbild {@code DivisionSignalProcessor}):
 *
 * <ol>
 *   <li>Mandant ueber {@code PROD_FIRMA.EXTERNALID} aufloesen ({@code runAsSystem}); unbekannt:
 *       INFO und verwerfen. Alles Weitere unter {@code runWithTenant} des Signal-Mandanten.
 *   <li>Quittung vorhanden ({@code PROCESSED} oder {@code DEAD}): nichts tun.
 *   <li>{@code FirmProviderChanged}: Abrufstart nehmen, Firma abrufen, dann eine Transaktion mit
 *       Quittung ({@code FIRMA_REF} = Firma) und {@link FirmRelationProjectionService#apply}.
 *   <li>{@code CorporateGroupEdgeChanged} (Entscheid 1, Endpunkte nicht in den Headern): Endpunkte
 *       der Kante lokal in {@code TASK_KONZERN_KANTE} suchen, deren Mandanten in {@code
 *       TASK_VERBUND_FIRMA}; alle HTTP-Abrufe vor der Transaktion, dann eine Transaktion mit
 *       Quittung ({@code FIRMA_REF} leer) und der Projektion je Endpunkt unter dessen Mandanten.
 *       Ist die Kante lokal unbekannt, folgt erst der Gesamtabruf des Kanten-Mandanten ({@link
 *       #resyncTenant}), dann die Quittung. Was dabei fehlt, holt der Nachtlauf.
 * </ol>
 *
 * <p>Geschrieben wird nur im {@link FirmRelationSyncScope}. Laufzeitfehler: unterhalb von {@code
 * max-delivery-attempts} (mindestens 1) WARN und erneut werfen, damit der Broker neu zustellt; am
 * Limit ERROR und Quittung {@code DEAD} in eigener Transaktion, kein Wurf. Ist am Limit der Mandant
 * nicht aufgeloest, ist keine {@code DEAD}-Zeile moeglich; die Ausnahme geht dann an den Broker
 * zurueck (Dead-Letter).
 */
@Service
@EnableConfigurationProperties(FirmRelationSyncProperties.class)
public class FirmRelationSignalProcessor {

  private static final Logger log = LoggerFactory.getLogger(FirmRelationSignalProcessor.class);

  private final FirmRelationClient client;
  private final FirmRelationProjectionService projection;
  private final TaskEventReceiptStore store;
  private final FirmReadRepository firmRepository;
  private final TaskFirmRelationQueryRepository relations;
  private final TaskGroupEdgeQueryRepository edges;
  private final TransactionTemplate transactionTemplate;
  private final int maxDeliveryAttempts;
  private final int pageSize;
  private final Clock clock;

  /**
   * Spring-Konstruktor: Uhr der Persistenz-Zone.
   *
   * @param client Abruf bei application
   * @param projection lokale Projektion
   * @param store Ereignis-Quittungen
   * @param firmRepository Aufloesung der Mandanten-UUID
   * @param relations Firmenkoepfe der Projektion
   * @param edges Konzern-Kanten der Projektion
   * @param transactionManager Transaktionen fuer Quittung und Projektion
   * @param properties Konfiguration des Abgleichs ({@code max-delivery-attempts}, {@code
   *     resync.page-size})
   * @param persistenceZoneId {@code app.time.persistence-zone}
   */
  @Autowired
  public FirmRelationSignalProcessor(
      final FirmRelationClient client,
      final FirmRelationProjectionService projection,
      final TaskEventReceiptStore store,
      final FirmReadRepository firmRepository,
      final TaskFirmRelationQueryRepository relations,
      final TaskGroupEdgeQueryRepository edges,
      final PlatformTransactionManager transactionManager,
      final FirmRelationSyncProperties properties,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String persistenceZoneId) {
    this(
        client,
        projection,
        store,
        firmRepository,
        relations,
        edges,
        transactionManager,
        properties.maxDeliveryAttempts(),
        properties.resync() == null ? 500 : properties.resync().pageSize(),
        Clock.system(ZoneId.of(persistenceZoneId)));
  }

  /**
   * Konstruktor fuer Tests mit eigener Uhr.
   *
   * @param client Abruf bei application
   * @param projection lokale Projektion
   * @param store Ereignis-Quittungen
   * @param firmRepository Aufloesung der Mandanten-UUID
   * @param relations Firmenkoepfe der Projektion
   * @param edges Konzern-Kanten der Projektion
   * @param transactionManager Transaktionen fuer Quittung und Projektion
   * @param maxDeliveryAttempts Zustellversuche bis zur {@code DEAD}-Quittung
   * @param pageSize Seitengroesse des Gesamtabrufs
   * @param clock Uhr in der Persistenz-Zone (Abrufstart)
   */
  FirmRelationSignalProcessor(
      final FirmRelationClient client,
      final FirmRelationProjectionService projection,
      final TaskEventReceiptStore store,
      final FirmReadRepository firmRepository,
      final TaskFirmRelationQueryRepository relations,
      final TaskGroupEdgeQueryRepository edges,
      final PlatformTransactionManager transactionManager,
      final int maxDeliveryAttempts,
      final int pageSize,
      final Clock clock) {
    this.client = client;
    this.projection = projection;
    this.store = store;
    this.firmRepository = firmRepository;
    this.relations = relations;
    this.edges = edges;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.maxDeliveryAttempts = Math.max(1, maxDeliveryAttempts);
    this.pageSize = Math.max(1, Math.min(pageSize, FirmRelationClient.MAX_PAGE_SIZE));
    this.clock = clock;
  }

  /**
   * Verarbeitet ein Signal.
   *
   * @param signal geprueftes Signal (Zustellversuch in {@link FirmRelationSignal#deliveryAttempt})
   * @throws RuntimeException unterhalb des Zustelllimits, damit der Broker neu zustellt; am Limit
   *     nur, wenn der Mandant nicht aufgeloest werden konnte
   */
  public void process(final FirmRelationSignal signal) {
    Objects.requireNonNull(signal, "signal");
    if (!signal.isFirmSignal() && !signal.isEdgeSignal()) {
      log.warn(
          "Firmenbeziehungs-Signal {}: unbekanntes Ereignis {}, verworfen.",
          signal.eventId(),
          signal.eventName());
      return;
    }
    final UUID receiptFirmRef = signal.isFirmSignal() ? signal.aggregateId() : null;
    TenantInfo tenant = null;
    try {
      final Optional<Long> tenantId =
          TenantContextHolder.runAsSystem(
              () -> firmRepository.findTenantIdByUuid(signal.tenantUuid()));
      if (tenantId.isEmpty()) {
        log.info(
            "Firmenbeziehungs-Signal {}: Mandant {} unbekannt oder nicht aktiv, verworfen.",
            signal.eventId(),
            signal.tenantUuid());
        return;
      }
      tenant = new TenantInfo(signal.tenantUuid(), tenantId.get());
      final TenantInfo signalTenant = tenant;
      TenantContextHolder.runWithTenant(
          signalTenant,
          () -> {
            handle(signal, signalTenant, receiptFirmRef);
            return null;
          });
    } catch (final RuntimeException e) {
      final int attempt = signal.deliveryAttempt();
      if (attempt < maxDeliveryAttempts) {
        log.warn(
            "Firmenbeziehungs-Signal {} ({}, Mandant {}, Aggregat {}): Zustellversuch {} von {}"
                + " fehlgeschlagen, erneute Zustellung. Grund: {}",
            signal.eventId(),
            signal.eventName(),
            signal.tenantUuid(),
            signal.aggregateId(),
            attempt,
            maxDeliveryAttempts,
            e.getMessage());
        throw e;
      }
      if (tenant == null) {
        // Ohne aufgeloesten Mandanten ist keine DEAD-Zeile moeglich (Fremdschluessel auf den
        // Mandanten): Fehler an den Broker zurueckgeben, dessen Dead-Letter-Address macht ihn
        // sichtbar.
        log.error(
            "Firmenbeziehungs-Signal {} ({}, Mandant {}, Aggregat {}): Zustellversuch {} von {}"
                + " fehlgeschlagen, nicht quittierbar ohne Mandant, Rueckgabe an den Broker"
                + " (Dead-Letter).",
            signal.eventId(),
            signal.eventName(),
            signal.tenantUuid(),
            signal.aggregateId(),
            attempt,
            maxDeliveryAttempts,
            e);
        throw e;
      }
      log.error(
          "Firmenbeziehungs-Signal {} ({}, Mandant {}, Aggregat {}): Zustellversuch {} von {}"
              + " fehlgeschlagen, endgueltig verworfen (DEAD).",
          signal.eventId(),
          signal.eventName(),
          signal.tenantUuid(),
          signal.aggregateId(),
          attempt,
          maxDeliveryAttempts,
          e);
      final TenantInfo deadTenant = tenant;
      TenantContextHolder.runWithTenant(
          deadTenant,
          () -> {
            store.markDeadForFirm(signal.tenantUuid(), signal.eventId(), receiptFirmRef, reason(e));
            return null;
          });
    }
  }

  /**
   * Gesamtabruf eines Mandanten ohne Quittung (Kanten-Signal mit unbekannter Kante, Nachtlauf):
   * alle Seiten abrufen und jede Seite in einer Transaktion uebernehmen; stimmt die Zahl der
   * gelesenen Firmen nicht mit {@code totalFirms} ueberein, scheitert der Abgleich ohne weiteren
   * Abruf. Danach lokal aktive Firmen, die keine Seite lieferte, einzeln abrufen, damit erst ein
   * bestaetigtes 404 sie deaktiviert (eine Firma kann zwischen zwei Seiten verrutschen).
   *
   * @param tenantId interne Mandanten-ID
   * @param tenantUuid Mandanten-UUID
   * @return Zahl der uebernommenen Firmenstaende
   * @throws RuntimeException bei technischem Fehler des Abrufs oder der Datenbank
   */
  public int resyncTenant(final long tenantId, final UUID tenantUuid) {
    Objects.requireNonNull(tenantUuid, "tenantUuid");
    return TenantContextHolder.runWithTenant(
        new TenantInfo(tenantUuid, tenantId), () -> resyncInTenant(tenantUuid));
  }

  private int resyncInTenant(final UUID tenantUuid) {
    final Set<UUID> delivered = new HashSet<>();
    int applied = 0;
    int page = 0;
    boolean more = true;
    FirmRelationsPagePayload firstInfo = null;
    while (more) {
      final LocalDateTime fetchStartedAt = LocalDateTime.now(clock);
      final TenantFirmRelationsPayload payload = client.fetchTenantPage(tenantUuid, page, pageSize);
      final List<FirmRelationStatePayload> firms = payload.firms();
      final FirmRelationsPagePayload info = payload.page();
      if (firstInfo == null) {
        firstInfo = info;
      }
      requireConsistentPage(tenantUuid, page, firstInfo, info, firms.isEmpty());
      applyInSyncTransaction(
          () -> {
            for (final FirmRelationStatePayload state : firms) {
              projection.apply(
                  state.firmId(), new FirmRelationFetchResult.Found(state), fetchStartedAt);
            }
          });
      for (final FirmRelationStatePayload state : firms) {
        delivered.add(state.firmId());
      }
      applied += firms.size();
      page++;
      more = page < info.totalPages();
    }
    // Vor dem Abruf der uebrigen Firmen: kein Abschluss, wenn weniger oder mehr Firmen kamen.
    requireAllFirmsRead(tenantUuid, firstInfo, delivered.size());
    for (final TaskFirmRelation head : relations.findActiveHeads()) {
      final UUID firmRef = head.getFirmRef();
      if (delivered.contains(firmRef)) {
        continue;
      }
      final LocalDateTime fetchStartedAt = LocalDateTime.now(clock);
      final FirmRelationFetchResult result = client.fetchFirm(tenantUuid, firmRef);
      applyInSyncTransaction(() -> projection.apply(firmRef, result, fetchStartedAt));
      applied++;
    }
    log.info(
        "Gesamtabruf der Firmenbeziehungen von Mandant {}: {} Firmenstaende uebernommen.",
        tenantUuid,
        applied);
    return applied;
  }

  /**
   * Prueft eine Seite des Gesamtabrufs gegen die erste: Seitenzahl und Firmenzahl duerfen sich
   * nicht aendern, und eine leere Seite darf nicht vor der letzten Seite stehen. Sonst endete der
   * Abruf still zu frueh, und die lokal aktiven Firmen ausserhalb der gelieferten Seiten gaelten
   * als abgeglichen. Der Abgleich des Mandanten scheitert dann.
   */
  private static void requireConsistentPage(
      final UUID tenantUuid,
      final int page,
      final FirmRelationsPagePayload first,
      final FirmRelationsPagePayload info,
      final boolean empty) {
    if (!first.totalPages().equals(info.totalPages())
        || !first.totalFirms().equals(info.totalFirms())) {
      throw new FirmRelationFetchException(
          "Gesamtabruf der Firmenbeziehungen von Mandant "
              + tenantUuid
              + ": Seite "
              + page
              + " nennt "
              + info.totalPages()
              + " Seiten und "
              + info.totalFirms()
              + " Firmen, die erste "
              + first.totalPages()
              + " und "
              + first.totalFirms()
              + ".");
    }
    if (empty && page + 1 < info.totalPages()) {
      throw new FirmRelationFetchException(
          "Gesamtabruf der Firmenbeziehungen von Mandant "
              + tenantUuid
              + ": Seite "
              + page
              + " ist leer, obwohl "
              + info.totalPages()
              + " Seiten angekuendigt sind.");
    }
  }

  /**
   * Prueft nach der letzten Seite, dass die Zahl der gelesenen, verschiedenen Firmen {@code
   * totalFirms} entspricht. Sonst (etwa {@code totalPages = 0} oder eine leere letzte Seite trotz
   * positivem {@code totalFirms}) ist der Abruf unvollstaendig, und die lokal aktiven Firmen
   * ausserhalb der gelieferten Seiten duerften nicht einzeln abgerufen und deaktiviert werden.
   */
  private static void requireAllFirmsRead(
      final UUID tenantUuid, final FirmRelationsPagePayload first, final int read) {
    if (read != first.totalFirms()) {
      throw new FirmRelationFetchException(
          "Gesamtabruf der Firmenbeziehungen von Mandant "
              + tenantUuid
              + " unvollstaendig: "
              + read
              + " verschiedene Firmen gelesen, "
              + first.totalFirms()
              + " angekuendigt ("
              + first.totalPages()
              + " Seiten).");
    }
  }

  private void handle(
      final FirmRelationSignal signal, final TenantInfo tenant, final UUID receiptFirmRef) {
    if (store.isProcessed(signal.tenantUuid(), signal.eventId())) {
      log.debug("Firmenbeziehungs-Signal {}: bereits quittiert.", signal.eventId());
      return;
    }
    if (signal.isFirmSignal()) {
      final UUID firmRef = signal.aggregateId();
      final LocalDateTime fetchStartedAt = LocalDateTime.now(clock);
      final FirmRelationFetchResult result = client.fetchFirm(signal.tenantUuid(), firmRef);
      claimInSyncTransaction(
          signal, receiptFirmRef, () -> projection.apply(firmRef, result, fetchStartedAt));
      return;
    }
    handleEdge(signal, tenant);
  }

  /** Kanten-Signal nach Entscheid 1; Quittung ohne {@code FIRMA_REF}. */
  private void handleEdge(final FirmRelationSignal signal, final TenantInfo tenant) {
    final UUID edgeRef = signal.aggregateId();
    final List<TaskGroupEdge> rows =
        TenantContextHolder.runAsSystem(() -> edges.findAllByEdgeRef(edgeRef));
    if (rows.isEmpty()) {
      log.info(
          "Firmenbeziehungs-Signal {}: Kante {} lokal unbekannt, Gesamtabruf von Mandant {}.",
          signal.eventId(),
          edgeRef,
          tenant.uuid());
      resyncTenant(tenant.id(), tenant.uuid());
      claimInSyncTransaction(signal, null, () -> {});
      return;
    }
    final Set<UUID> endpoints = new LinkedHashSet<>();
    for (final TaskGroupEdge row : rows) {
      addIfPresent(endpoints, row.getParentRef());
      addIfPresent(endpoints, row.getChildRef());
    }
    final List<FirmTenantRow> owners =
        TenantContextHolder.runAsSystem(() -> relations.findTenantsOfFirms(endpoints));
    final List<EndpointFetch> fetches = new ArrayList<>(owners.size());
    for (final FirmTenantRow owner : owners) {
      final LocalDateTime fetchStartedAt = LocalDateTime.now(clock);
      fetches.add(
          new EndpointFetch(
              owner, client.fetchFirm(owner.tenantUuid(), owner.firmRef()), fetchStartedAt));
    }
    if (owners.stream().map(FirmTenantRow::firmRef).distinct().count() < endpoints.size()) {
      log.info(
          "Firmenbeziehungs-Signal {}: nicht alle Endpunkte der Kante {} lokal gefuehrt; den Rest"
              + " holt der Nachtlauf.",
          signal.eventId(),
          edgeRef);
    }
    claimInSyncTransaction(
        signal,
        null,
        () -> {
          for (final EndpointFetch fetch : fetches) {
            final FirmTenantRow owner = fetch.owner();
            TenantContextHolder.runWithTenant(
                new TenantInfo(owner.tenantUuid(), owner.tenantId()),
                () -> projection.apply(owner.firmRef(), fetch.result(), fetch.fetchStartedAt()));
          }
        });
  }

  /** Quittung und Handler in einer Transaktion im Sync-Scope; verliert der Claim: rollback-only. */
  private void claimInSyncTransaction(
      final FirmRelationSignal signal, final UUID receiptFirmRef, final Runnable handler) {
    FirmRelationSyncScope.call(
        () -> {
          transactionTemplate.executeWithoutResult(
              status -> {
                if (!store.executeOnceForFirm(
                    signal.tenantUuid(), signal.eventId(), receiptFirmRef, handler)) {
                  log.info(
                      "Firmenbeziehungs-Signal {}: bereits von anderer Stelle quittiert, nichts"
                          + " geschrieben.",
                      signal.eventId());
                  status.setRollbackOnly();
                }
              });
          return null;
        });
  }

  /** Aktion in einer Transaktion im Sync-Scope, ohne Quittung (Gesamtabruf). */
  private void applyInSyncTransaction(final Runnable action) {
    FirmRelationSyncScope.call(
        () -> {
          transactionTemplate.executeWithoutResult(status -> action.run());
          return null;
        });
  }

  private static void addIfPresent(final Set<UUID> target, final UUID value) {
    if (value != null) {
      target.add(value);
    }
  }

  private static String reason(final RuntimeException e) {
    return e.getClass().getSimpleName() + ": " + e.getMessage();
  }

  /** Ergebnis eines Endpunkt-Abrufs vor der Transaktion. */
  private record EndpointFetch(
      FirmTenantRow owner, FirmRelationFetchResult result, LocalDateTime fetchStartedAt) {}
}
