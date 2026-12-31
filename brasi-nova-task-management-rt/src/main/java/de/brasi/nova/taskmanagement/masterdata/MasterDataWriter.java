package de.brasi.nova.taskmanagement.masterdata;

import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.FirmSnapshot;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.model.NovaEntity;
import io.keel.framework.api.repository.NovaRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Schreibt Stammsatz und Abrufstand atomar ueber KSF. Die Bereichssperre am Abrufstand serialisiert
 * gleiche UUIDs, einschliesslich Erstanlagen. HTTP gehoert nicht in diese Klasse.
 */
@Service
public class MasterDataWriter {

  public enum Outcome {
    APPLIED,
    SKIPPED,
    STALE,
    CONFLICT,
    ERROR
  }

  private final FirmReadRepository firms;
  private final UserReadRepository users;
  private final TaskMasterDataSyncStateRepository states;
  private final TransactionTemplate transaction;
  private final long technicalTenantId;

  public MasterDataWriter(
      final FirmReadRepository firms,
      final UserReadRepository users,
      final TaskMasterDataSyncStateRepository states,
      final PlatformTransactionManager manager,
      @Value("${ksf.sequence.default.tenant-id:1000000001}") final long technicalTenantId) {
    this.firms = firms;
    this.users = users;
    this.states = states;
    this.technicalTenantId = technicalTenantId;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  public Outcome applyFirm(final MasterDataRequest request, final FirmSnapshot snapshot) {
    requireRequest(request, Kind.FIRM, snapshot.id());
    return write(
        request,
        () -> {
          final Optional<Firm> existing = firms.findByUuid(request.sourceRef().toString());
          if (existing.isEmpty() && snapshot.state().entityState() != EntityState.ACTIVE) {
            return Outcome.SKIPPED;
          }
          Firm firm = existing.orElseGet(Firm::new);
          if (firm.getId() == null) {
            firm.setUuid(request.sourceRef());
            firm.setTenantId(TenantInfo.global().id());
            firm.setValidFrom(request.startedAt().toLocalDate());
          } else {
            firm = reactivate(firms, firm, snapshot.state().entityState());
          }
          firm.setName(snapshot.name());
          firm.setShortName(snapshot.shortName());
          firm.setAbbreviation(snapshot.abbreviation());
          firm.setValidTo(null);
          final Firm candidate = firm;
          if (candidate.getId() == null) {
            TenantContextHolder.runWithTenant(TenantInfo.global(), () -> firms.save(candidate));
          } else {
            firms.save(candidate);
          }
          changeState(firms, candidate, snapshot.state().entityState());
          return Outcome.APPLIED;
        });
  }

  public Outcome applyEmployee(final MasterDataRequest request, final EmployeeSnapshot snapshot) {
    requireRequest(request, Kind.EMPLOYEE, snapshot.id());
    return write(
        request,
        () -> {
          final Optional<User> existing = users.findByUuid(request.sourceRef().toString());
          if (existing.isEmpty() && snapshot.state().entityState() != EntityState.ACTIVE) {
            return Outcome.SKIPPED;
          }
          final Optional<Firm> firm = firms.findByUuid(request.tenantRef().toString());
          if (firm.isEmpty()) {
            throw new MasterDataFetchException("MISSING_FIRM");
          }
          if (existing.isPresent()
              && !Objects.equals(existing.get().getTenantId(), firm.get().getId())) {
            throw new Conflict("TENANT_CHANGED");
          }
          return TenantContextHolder.runWithTenant(
              new TenantInfo(firm.get().getUuid(), firm.get().getId()),
              () -> {
                final Optional<User> login = users.findByLoginNameAnyStatus(snapshot.loginName());
                if (login.isPresent() && !login.get().getUuid().equals(request.sourceRef())) {
                  throw new Conflict("DUPLICATE_LOGIN");
                }
                User user = existing.orElseGet(User::new);
                if (user.getId() == null) {
                  user.setUuid(request.sourceRef());
                  user.setTenantId(firm.get().getId());
                } else {
                  user = reactivate(users, user, snapshot.state().entityState());
                }
                user.setFullName(snapshot.fullName());
                user.setLoginName(snapshot.loginName());
                users.save(user);
                changeState(users, user, snapshot.state().entityState());
                return Outcome.APPLIED;
              });
        });
  }

  /** Technische Fehler werden in eigener Transaktion auch ohne Firma festgehalten. */
  public Outcome recordFailure(final MasterDataRequest request, final String code) {
    return write(request, () -> Outcome.ERROR, code);
  }

  private Outcome write(final MasterDataRequest request, final Supplier<Outcome> work) {
    return write(request, work, null);
  }

  private Outcome write(
      final MasterDataRequest request, final Supplier<Outcome> work, final String code) {
    return TenantContextHolder.runAsSystem(
        () ->
            transaction.execute(
                status -> {
                  final Optional<TaskMasterDataSyncState> locked =
                      states.findForUpdate(
                          request.kind().name(), request.sourceRef(), technicalTenantId);
                  if (locked.isPresent()
                      && !request.startedAt().isAfter(locked.get().getFetchStartedAt())) {
                    return Outcome.STALE;
                  }
                  final TaskMasterDataSyncState state =
                      locked.orElseGet(TaskMasterDataSyncState::new);
                  final boolean tenantChanged =
                      locked.isPresent()
                          && !Objects.equals(state.getTenantRef(), request.tenantRef());
                  Outcome outcome;
                  String conflictReason = null;
                  if (tenantChanged) {
                    outcome = Outcome.CONFLICT;
                    conflictReason = "TENANT_CHANGED";
                  } else {
                    try {
                      outcome = work.get();
                    } catch (final Conflict conflict) {
                      outcome = Outcome.CONFLICT;
                      conflictReason = conflict.getMessage();
                    }
                  }
                  if (state.getId() == null) {
                    state.setTenantId(technicalTenantId);
                    state.setKind(request.kind().name());
                    state.setSourceRef(request.sourceRef());
                    state.setTenantRef(request.tenantRef());
                  }
                  state.setFetchStartedAt(request.startedAt());
                  state.setOutcome(outcome.name());
                  state.setErrorReason(
                      outcome == Outcome.ERROR
                          ? safeCode(code)
                          : outcome == Outcome.CONFLICT ? conflictReason : null);
                  states.save(state);
                  return outcome;
                }));
  }

  private static String safeCode(final String code) {
    return code != null && code.matches("[A-Z0-9_]{1,255}") ? code : "PROCESSING_ERROR";
  }

  private static final class Conflict extends RuntimeException {
    private Conflict(final String code) {
      super(code);
    }
  }

  private static void requireRequest(
      final MasterDataRequest request, final Kind kind, final java.util.UUID actual) {
    if (request.kind() != kind || !request.sourceRef().equals(actual)) {
      throw new IllegalArgumentException("Abruf und Snapshot passen nicht zusammen.");
    }
  }

  /** Nach einem Statuswechsel neu lesen: KSF hat die Version bereits erhoeht. */
  private static <T extends NovaEntity<T>> T reactivate(
      final NovaRepository<T> repository, final T entity, final EntityState target) {
    if (entity.getEntityState() == EntityState.LOGICALDELETED
        && target != EntityState.LOGICALDELETED) {
      repository.undeleteById(entity.getId());
    } else if (target == EntityState.ACTIVE && entity.getEntityState() != EntityState.ACTIVE) {
      repository.activateAllById(List.of(entity.getId()));
    } else {
      return entity;
    }
    return repository.findByUuid(entity.getUuid().toString()).orElseThrow();
  }

  private static <T extends NovaEntity<T>> void changeState(
      final NovaRepository<T> repository, final T entity, final EntityState target) {
    if (entity.getEntityState() == target) {
      return;
    }
    switch (target) {
      case ACTIVE -> repository.activateAllById(List.of(entity.getId()));
      case DEACTIVE -> repository.deactivateAllByIds(List.of(entity.getId()));
      case LOGICALDELETED -> repository.deleteById(entity.getId());
      case PENDING -> {
        entity.setEntityState(target);
        repository.save(entity);
      }
    }
  }
}
