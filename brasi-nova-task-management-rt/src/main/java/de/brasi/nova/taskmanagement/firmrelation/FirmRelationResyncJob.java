package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.repository.FirmRelationResyncTenantRow;
import de.brasi.nova.taskmanagement.repository.TaskEventReceiptQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Selbstheilung des Firmenbeziehungs-Abgleichs (Intake #153, Thema 2), nur bei {@code
 * task-management.firm-relation-sync.enabled=true}: gleicht nach {@code resync.cron} die
 * Verbund-Projektion jedes bekannten Mandanten per Gesamtabruf ab und loescht danach Quittungen des
 * Firmenbeziehungs-Abgleichs, die aelter als {@code receipt-retention} sind.
 *
 * <p>Erfasst werden Mandanten mit Firmenkopf in {@code TASK_VERBUND_FIRMA} und Mandanten, die nur
 * eine {@code DEAD}-Quittung des Abgleichs haben ({@code
 * TaskFirmRelationQueryRepository#findTenantsForResync}). Grenze: Die {@code DEAD}-Spur verfaellt
 * nach {@code receipt-retention}; ein bis dahin nicht geheilter Mandant ohne Firmenkopf wird danach
 * nicht mehr erfasst, dann hilft nur ein neues Signal. Im Lauf kommt der Resync vor der
 * Aufbewahrung. Quittungen des Abteilungs-Abgleichs loescht dieser Job nie, und der
 * Abteilungs-Nachtlauf loescht diese Quittungen nie: die {@code DEAD}-Spur haelt die volle {@code
 * receipt-retention} dieses Jobs.
 *
 * <p>Gelesen und geloescht wird mandantenuebergreifend unter {@code runAsSystem}; jeder Gesamtabruf
 * laeuft ueber {@link FirmRelationSignalProcessor#resyncTenant} unter seinem Mandanten. Ein Fehler
 * bei einem Mandanten wird als WARN gemeldet und unterbricht den Lauf nicht.
 */
@Component
@ConditionalOnProperty(
    prefix = FirmRelationSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class FirmRelationResyncJob {

  private static final Logger log = LoggerFactory.getLogger(FirmRelationResyncJob.class);

  private final TaskFirmRelationQueryRepository relationRepository;
  private final TaskEventReceiptQueryRepository receiptRepository;
  private final FirmRelationSignalProcessor processor;
  private final FirmRelationSyncProperties properties;
  private final Clock clock;

  /**
   * Spring-Konstruktor: Uhr der Persistenz-Zone.
   *
   * @param relationRepository Repository der Firmenkoepfe
   * @param receiptRepository Repository der Quittungen
   * @param processor Gesamtabruf je Mandant
   * @param properties Konfiguration des Firmenbeziehungs-Abgleichs
   * @param persistenceZoneId {@code app.time.persistence-zone}
   */
  @Autowired
  public FirmRelationResyncJob(
      final TaskFirmRelationQueryRepository relationRepository,
      final TaskEventReceiptQueryRepository receiptRepository,
      final FirmRelationSignalProcessor processor,
      final FirmRelationSyncProperties properties,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String persistenceZoneId) {
    this(
        relationRepository,
        receiptRepository,
        processor,
        properties,
        Clock.system(ZoneId.of(persistenceZoneId)));
  }

  /**
   * Konstruktor fuer Tests mit eigener Uhr.
   *
   * @param relationRepository Repository der Firmenkoepfe
   * @param receiptRepository Repository der Quittungen
   * @param processor Gesamtabruf je Mandant
   * @param properties Konfiguration des Firmenbeziehungs-Abgleichs
   * @param clock Uhr in der Persistenz-Zone (Stichtag der Aufbewahrung)
   */
  FirmRelationResyncJob(
      final TaskFirmRelationQueryRepository relationRepository,
      final TaskEventReceiptQueryRepository receiptRepository,
      final FirmRelationSignalProcessor processor,
      final FirmRelationSyncProperties properties,
      final Clock clock) {
    this.relationRepository = relationRepository;
    this.receiptRepository = receiptRepository;
    this.processor = processor;
    this.properties = properties;
    this.clock = clock;
  }

  /** Geplanter Lauf: erst Resync, dann Aufbewahrung. */
  @Scheduled(cron = "${task-management.firm-relation-sync.resync.cron}")
  public void run() {
    resyncAll();
    purgeReceipts();
  }

  /**
   * Gleicht die Verbund-Projektion aller bekannten Mandanten per Gesamtabruf ab.
   *
   * @return Zahl der erfolgreich abgeglichenen Mandanten
   */
  public int resyncAll() {
    final List<FirmRelationResyncTenantRow> rows =
        TenantContextHolder.runAsSystem(relationRepository::findTenantsForResync);
    int succeeded = 0;
    for (final FirmRelationResyncTenantRow row : rows) {
      try {
        final int firms = processor.resyncTenant(row.tenantId(), row.tenantUuid());
        succeeded++;
        log.debug(
            "Resync Verbund-Projektion Mandant {}: {} Firmenstaende uebernommen.",
            row.tenantUuid(),
            firms);
      } catch (final RuntimeException e) {
        log.warn(
            "Resync Verbund-Projektion Mandant {} fehlgeschlagen, weiter mit dem naechsten."
                + " Grund: {}",
            row.tenantUuid(),
            e.getMessage());
      }
    }
    log.info(
        "Resync der Verbund-Projektion: {} von {} Mandanten abgeglichen, {} fehlgeschlagen.",
        succeeded,
        rows.size(),
        rows.size() - succeeded);
    return succeeded;
  }

  /**
   * Loescht Quittungen des Firmenbeziehungs-Abgleichs aller Mandanten, die aelter als {@code
   * receipt-retention} sind; Quittungen des Abteilungs-Abgleichs bleiben stehen.
   *
   * <p>Ohne umgebende Transaktion: das einzelne {@code DELETE} laeuft im Autocommit, wie bei {@code
   * DivisionResyncJob#purgeReceipts}.
   *
   * @return Zahl der geloeschten Quittungen
   */
  public int purgeReceipts() {
    final Duration retention = properties.receiptRetention();
    if (retention == null || retention.isNegative() || retention.isZero()) {
      log.warn(
          "Aufbewahrung der Quittungen uebersprungen: {}.receipt-retention fehlt oder ist nicht"
              + " positiv.",
          FirmRelationSyncProperties.PREFIX);
      return 0;
    }
    final LocalDateTime cutoff = LocalDateTime.now(clock).minus(retention);
    final int deleted =
        TenantContextHolder.runAsSystem(
            () -> receiptRepository.deleteFirmRelationReceiptsOlderThan(cutoff));
    log.info(
        "Aufbewahrung Firmenbeziehungs-Abgleich: {} Quittungen vor {} geloescht.", deleted, cutoff);
    return deleted;
  }
}
