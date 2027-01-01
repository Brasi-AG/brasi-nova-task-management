package de.brasi.nova.taskmanagement.personfirm;

import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.DivisionCandidateRow;
import de.brasi.nova.taskmanagement.repository.TaskDivisionMemberQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskDivisionQueryRepository;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

/**
 * KSF-Query-Delegat bindet den Schalter zentral an die bestehenden Repository-Vertraege. Provider
 * vermeiden die Aufloesung des eigenen Repositorys waehrend dessen Erstellung. Die SQL-Abfragen
 * binden ihren Mandanten weiter ausschliesslich aus dem KSF-Kontext.
 */
public class PersonFirmSelectionQueries {
  @Autowired private ObjectProvider<UserReadRepository> users;
  @Autowired private ObjectProvider<TaskDivisionQueryRepository> divisions;
  @Autowired private ObjectProvider<TaskDivisionMemberQueryRepository> members;

  private boolean enabled;

  /** Repository-Delegaten koennen vor der Registrierung der Platzhalteraufloesung entstehen. */
  @Autowired
  void bindSelectionSwitch(final Environment environment) {
    enabled =
        environment.getProperty(PersonFirmSyncProperties.PREFIX + ".enabled", Boolean.class, false);
  }

  public List<User> findActiveByUuids(final Collection<UUID> uuids) {
    return users.getObject().findEligibleByUuids(uuids, enabled);
  }

  public List<User> findFirstPage(final String like, final int limit) {
    return users.getObject().findEligibleFirstPage(like, limit, enabled);
  }

  public List<User> findPage(final String like, final UUID afterExternalId, final int limit) {
    return users.getObject().findEligiblePage(like, afterExternalId, limit, enabled);
  }

  public List<DivisionCandidateRow> findCandidates(final String like, final int limit) {
    return divisions.getObject().findEligibleCandidates(like, limit, enabled);
  }

  public List<DivisionCandidateRow> findCandidatesByRefs(final Collection<UUID> refs) {
    return divisions.getObject().findEligibleCandidatesByRefs(refs, enabled);
  }

  public List<UUID> findDistinctEmployeeRefsByDivisionIds(
      final Collection<Long> divisionIds, final int limit) {
    final var repository = members.getObject();
    return enabled
        ? repository.findEligibleEmployeeRefsByDivisionIds(divisionIds, limit, true)
        : repository.findRawEmployeeRefsByDivisionIds(divisionIds, limit);
  }
}
