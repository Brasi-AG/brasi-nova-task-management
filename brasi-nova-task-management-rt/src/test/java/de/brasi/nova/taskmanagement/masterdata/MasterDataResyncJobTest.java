package de.brasi.nova.taskmanagement.masterdata;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.MasterDataResyncRow;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Alle bekannten Objekte und Fehler werden einmal erfasst, Firmen stets vor Mitarbeitern. */
class MasterDataResyncJobTest {

  @Test
  void known_rows_and_failures_are_complete_deduplicated_and_ordered() {
    final FirmReadRepository firms = mock(FirmReadRepository.class);
    final UserReadRepository users = mock(UserReadRepository.class);
    final TaskMasterDataSyncStateRepository states = mock(TaskMasterDataSyncStateRepository.class);
    final MasterDataProcessor processor = mock(MasterDataProcessor.class);
    final UUID company = UUID.randomUUID();
    final UUID failedCompany = UUID.randomUUID();
    final UUID person = UUID.randomUUID();
    final UUID failedPerson = UUID.randomUUID();
    when(firms.findAllForMasterDataResync())
        .thenReturn(List.of(new MasterDataResyncRow(company, company)));
    when(users.findAllForMasterDataResync())
        .thenReturn(List.of(new MasterDataResyncRow(company, person)));
    when(states.findFailures(1000000001L))
        .thenReturn(
            List.of(
                failure(Kind.FIRM, company, company),
                    failure(Kind.FIRM, failedCompany, failedCompany),
                failure(Kind.EMPLOYEE, company, person),
                    failure(Kind.EMPLOYEE, company, failedPerson)));
    // Ein nicht speicherbarer Fehler darf den restlichen Nachtlauf nicht abbrechen.
    doThrow(new IllegalStateException("synthetischer Fehler"))
        .when(processor)
        .resync(Kind.FIRM, company, company);
    new MasterDataResyncJob(firms, users, states, processor, 1000000001L).run();
    final var order = inOrder(processor);
    order.verify(processor).resync(Kind.FIRM, company, company);
    order.verify(processor).resync(Kind.FIRM, failedCompany, failedCompany);
    order.verify(processor).resync(Kind.EMPLOYEE, company, person);
    order.verify(processor).resync(Kind.EMPLOYEE, company, failedPerson);
    order.verifyNoMoreInteractions();
  }

  private static TaskMasterDataSyncState failure(
      final Kind kind, final UUID tenant, final UUID ref) {
    final var state = new TaskMasterDataSyncState();
    state.setKind(kind.name());
    state.setTenantRef(tenant);
    state.setSourceRef(ref);
    state.setOutcome("ERROR");
    return state;
  }
}
