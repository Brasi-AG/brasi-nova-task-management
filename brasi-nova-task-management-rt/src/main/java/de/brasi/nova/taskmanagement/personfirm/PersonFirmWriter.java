package de.brasi.nova.taskmanagement.personfirm;

import de.brasi.nova.taskmanagement.entity.TaskPersonFirm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Eine kurze KSF-Transaktion je Person, ohne HTTP; Firmen stets nach interner ID sortiert. */
@Service
public class PersonFirmWriter {
  private final FirmReadRepository firms;
  private final TaskPersonFirmRepository pairs;
  private final TransactionTemplate transaction;

  public PersonFirmWriter(
      final FirmReadRepository firms,
      final TaskPersonFirmRepository pairs,
      final PlatformTransactionManager manager) {
    this.firms = firms;
    this.pairs = pairs;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /** Auch unbekannte Personen werden gespeichert; nur unbekannte Firmen werden uebersprungen. */
  public Counts apply(final UUID person, final Set<UUID> requested, final LocalDateTime fetchedAt) {
    Objects.requireNonNull(person);
    Objects.requireNonNull(requested);
    Objects.requireNonNull(fetchedAt);
    return TenantContextHolder.runAsSystem(
        () ->
            transaction.execute(
                status -> {
                  final Map<Long, UUID> desired = new TreeMap<>();
                  int skipped = 0;
                  for (final UUID firm : new TreeSet<>(requested)) {
                    final var id = firms.findTenantIdByUuidAnyStatus(firm);
                    if (id.isEmpty()) skipped++;
                    else desired.put(id.get(), firm);
                  }
                  final Map<Long, TaskPersonFirm> existing = new HashMap<>();
                  pairs
                      .findForPersonForUpdate(person)
                      .forEach(row -> existing.put(row.getTenantId(), row));
                  final Set<Long> ordered = new TreeSet<>(existing.keySet());
                  ordered.addAll(desired.keySet());
                  int set = 0;
                  int revoked = 0;
                  for (final long tenantId : ordered) {
                    final boolean active = desired.containsKey(tenantId);
                    TaskPersonFirm row = existing.get(tenantId);
                    final boolean wasActive =
                        row != null && row.getEntityState() == EntityState.ACTIVE;
                    if (!active && !wasActive) continue;
                    final UUID tenantRef =
                        active
                            ? desired.get(tenantId)
                            : firms
                                .findUuidByTenantIdAnyStatus(tenantId)
                                .orElseThrow(PersonFirmFetchException::new);
                    final TaskPersonFirm previous = row;
                    TenantContextHolder.runWithTenant(
                        new TenantInfo(tenantRef, tenantId),
                        () -> {
                          TaskPersonFirm candidate = previous;
                          if (candidate == null) {
                            candidate = new TaskPersonFirm();
                            candidate.setTenantId(tenantId);
                            candidate.setPersonRef(person);
                          } else if (active && !wasActive) {
                            pairs.activateAllById(List.of(candidate.getId()));
                            candidate =
                                pairs.findByUuid(candidate.getUuid().toString()).orElseThrow();
                          }
                          candidate.setFetchedAt(fetchedAt);
                          pairs.save(candidate);
                          if (!active && wasActive)
                            pairs.deactivateAllByIds(List.of(candidate.getId()));
                          return null;
                        });
                    if (active) set++;
                    else if (wasActive) revoked++;
                  }
                  return new Counts(set, revoked, skipped);
                }));
  }

  /** Zaehlt angenommene Paare, aktive Entzuege und unbekannte Firmen. */
  public record Counts(int set, int revoked, int skipped) {}
}
