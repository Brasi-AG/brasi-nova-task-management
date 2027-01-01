package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.State;
import de.brasi.nova.taskmanagement.masterdata.MasterDataWriter.Outcome;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** Fachliche Konflikte schreiben nur den Abrufstand und loesen keine Broker-Wiederholung aus. */
class MasterDataWriterTest {
  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID REF = UUID.randomUUID();
  private final FirmReadRepository firms = mock(FirmReadRepository.class);
  private final UserReadRepository users = mock(UserReadRepository.class);
  private final TaskMasterDataSyncStateRepository states =
      mock(TaskMasterDataSyncStateRepository.class);
  private MasterDataWriter writer;

  @BeforeEach
  void setUp() {
    final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    writer = new MasterDataWriter(firms, users, states, manager, 1000000001L);
    final Firm firm = new Firm();
    firm.setId(11L);
    firm.setTenantId(11L);
    firm.setUuid(TENANT);
    when(firms.findByUuid(TENANT.toString())).thenReturn(Optional.of(firm));
  }

  @Test
  void tenant_change_preserves_employee_and_records_exact_conflict() {
    final User employee = new User();
    employee.setId(42L);
    employee.setUuid(REF);
    employee.setTenantId(12L);
    employee.setFullName("Bestandsname");
    when(users.findByUuid(REF.toString())).thenReturn(Optional.of(employee));
    assertThat(writer.applyEmployee(request(), snapshot())).isEqualTo(Outcome.CONFLICT);
    assertThat(employee.getTenantId()).isEqualTo(12L);
    assertThat(employee.getFullName()).isEqualTo("Bestandsname");
    assertConflict("TENANT_CHANGED");
  }

  @Test
  void duplicate_login_preserves_both_employees_and_records_exact_conflict() {
    final User other = new User();
    other.setId(43L);
    other.setUuid(UUID.randomUUID());
    other.setTenantId(11L);
    when(users.findByLoginNameAnyStatus("synthetic-login")).thenReturn(Optional.of(other));
    assertThat(writer.applyEmployee(request(), snapshot())).isEqualTo(Outcome.CONFLICT);
    assertConflict("DUPLICATE_LOGIN");
  }

  private void assertConflict(final String reason) {
    verify(users, never()).save(any(User.class));
    verify(firms, never()).save(any(Firm.class));
    final ArgumentCaptor<TaskMasterDataSyncState> saved =
        ArgumentCaptor.forClass(TaskMasterDataSyncState.class);
    verify(states).save(saved.capture());
    assertThat(saved.getValue().getOutcome()).isEqualTo("CONFLICT");
    assertThat(saved.getValue().getErrorReason()).isEqualTo(reason);
    assertThat(saved.getValue().getSourceRef()).isEqualTo(REF);
  }

  private static MasterDataRequest request() {
    return new MasterDataRequest(Kind.EMPLOYEE, TENANT, REF, LocalDateTime.of(2026, 12, 31, 10, 0));
  }

  private static EmployeeSnapshot snapshot() {
    return new EmployeeSnapshot(REF, "Test", "Anna", "synthetic-login", new State("ACTIVE"));
  }
}
