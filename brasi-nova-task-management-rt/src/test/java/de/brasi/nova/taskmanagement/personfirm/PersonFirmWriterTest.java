package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import de.brasi.nova.taskmanagement.entity.TaskPersonFirm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import io.keel.framework.api.model.EntityState;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class PersonFirmWriterTest {
  @Test
  void unknown_person_can_be_stored_unknown_firm_is_skipped_and_existing_row_is_reused() {
    final var firms = mock(FirmReadRepository.class);
    final var pairs = mock(TaskPersonFirmRepository.class);
    final var manager = mock(PlatformTransactionManager.class);
    when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    final var writer = new PersonFirmWriter(firms, pairs, manager);
    final UUID person = UUID.randomUUID();
    final UUID firm = UUID.randomUUID();
    final UUID unknown = UUID.randomUUID();
    final var timestamp = LocalDateTime.of(2027, 1, 1, 12, 0);
    when(firms.findTenantIdByUuidAnyStatus(firm)).thenReturn(Optional.of(17L));
    when(firms.findUuidByTenantIdAnyStatus(17L)).thenReturn(Optional.of(firm));
    when(firms.findTenantIdByUuidAnyStatus(unknown)).thenReturn(Optional.empty());
    when(pairs.findForPersonForUpdate(person)).thenReturn(List.of());
    assertThat(writer.apply(person, Set.of(firm, unknown), timestamp))
        .isEqualTo(new PersonFirmWriter.Counts(1, 0, 1));
    final var saved = ArgumentCaptor.forClass(TaskPersonFirm.class);
    verify(pairs).save(saved.capture());
    final TaskPersonFirm row = saved.getValue();
    row.setId(123L);
    assertThat(row.getPersonRef()).isEqualTo(person);
    assertThat(row.getTenantId()).isEqualTo(17L);
    assertThat(row.getFetchedAt()).isEqualTo(timestamp);
    when(pairs.findForPersonForUpdate(person)).thenReturn(List.of(row));
    writer.apply(person, Set.of(firm), timestamp.plusMinutes(10));
    verify(pairs, times(2)).save(row);
    writer.apply(person, Set.of(), timestamp.plusMinutes(20));
    verify(pairs).deactivateAllByIds(List.of(123L));
    assertThat(row.getFetchedAt()).isEqualTo(timestamp.plusMinutes(20));
    assertThat(row.getEntityState()).isEqualTo(EntityState.ACTIVE);
    row.setEntityState(EntityState.DEACTIVE);
    clearInvocations(pairs, firms);
    assertThat(writer.apply(person, Set.of(), timestamp.plusMinutes(30)))
        .isEqualTo(new PersonFirmWriter.Counts(0, 0, 0));
    verify(pairs, never()).save(any());
    verify(pairs, never()).deactivateAllByIds(any());
    verifyNoInteractions(firms);
    assertThat(row.getFetchedAt()).isEqualTo(timestamp.plusMinutes(20));
  }
}
