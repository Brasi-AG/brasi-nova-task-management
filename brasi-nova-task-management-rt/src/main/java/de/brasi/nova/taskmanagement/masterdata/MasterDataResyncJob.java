package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.MasterDataResyncRow;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Selbstheilung aller bekannten Stammsaetze in jedem Status, ohne Erstbefuellung. */
@Component
@ConditionalOnProperty(
    prefix = "task-management.master-data-sync",
    name = "enabled",
    havingValue = "true")
public class MasterDataResyncJob {
  private static final Logger log = LoggerFactory.getLogger(MasterDataResyncJob.class);
  private final FirmReadRepository firms;
  private final UserReadRepository users;
  private final TaskMasterDataSyncStateRepository states;
  private final MasterDataProcessor processor;
  private final long technicalTenantId;

  public MasterDataResyncJob(
      final FirmReadRepository firms,
      final UserReadRepository users,
      final TaskMasterDataSyncStateRepository states,
      final MasterDataProcessor processor,
      @Value(MasterDataWriter.TECHNICAL_TENANT_ID_PROPERTY) final long technicalTenantId) {
    this.firms = firms;
    this.users = users;
    this.states = states;
    this.processor = processor;
    this.technicalTenantId = technicalTenantId;
  }

  @Scheduled(
      cron = "${task-management.master-data-sync.resync.cron:0 40 3 * * *}",
      zone = "${app.time.persistence-zone:Europe/Berlin}")
  public void run() {
    final List<TaskMasterDataSyncState> failures =
        TenantContextHolder.runAsSystem(() -> states.findFailures(technicalTenantId));
    refresh(
        Kind.FIRM, TenantContextHolder.runAsSystem(firms::findAllForMasterDataResync), failures);
    refresh(
        Kind.EMPLOYEE,
        TenantContextHolder.runAsSystem(users::findAllForMasterDataResync),
        failures);
  }

  private void refresh(
      final Kind kind,
      final List<MasterDataResyncRow> known,
      final List<TaskMasterDataSyncState> failures) {
    final Map<UUID, MasterDataResyncRow> rows = new LinkedHashMap<>();
    known.forEach(row -> rows.putIfAbsent(row.sourceRef(), row));
    failures.stream()
        .filter(state -> kind.name().equals(state.getKind()))
        .forEach(
            state ->
                rows.putIfAbsent(
                    state.getSourceRef(),
                    new MasterDataResyncRow(state.getTenantRef(), state.getSourceRef())));
    rows.values()
        .forEach(
            row -> {
              try {
                processor.resync(kind, row.tenantRef(), row.sourceRef());
              } catch (final RuntimeException failure) {
                log.warn(
                    "Stammdaten-Nachtlauf fuer {} in Mandant {} nicht speicherbar; Lauf wird fortgesetzt;"
                        + " Ausnahmeklassen: {}.",
                    row.sourceRef(),
                    row.tenantRef(),
                    MasterDataFailureLog.exceptionTypes(failure));
              }
            });
  }
}
