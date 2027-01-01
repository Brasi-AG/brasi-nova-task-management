package de.brasi.nova.taskmanagement.personfirm;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.repository.TaskDivisionMemberQueryRepository;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

class PersonFirmSelectionQueriesTest {
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void division_limit_uses_legacy_raw_members_only_when_disabled(final boolean enabled) {
    final TaskDivisionMemberQueryRepository repository =
        mock(TaskDivisionMemberQueryRepository.class);
    @SuppressWarnings("unchecked")
    final ObjectProvider<TaskDivisionMemberQueryRepository> provider = mock(ObjectProvider.class);
    when(provider.getObject()).thenReturn(repository);
    final var queries = new PersonFirmSelectionQueries();
    ReflectionTestUtils.setField(queries, "members", provider);
    ReflectionTestUtils.setField(queries, "enabled", enabled);
    queries.findDistinctEmployeeRefsByDivisionIds(List.of(17L), 4);
    if (enabled) {
      verify(repository).findEligibleEmployeeRefsByDivisionIds(List.of(17L), 4, true);
      verify(repository, never()).findRawEmployeeRefsByDivisionIds(List.of(17L), 4);
    } else {
      verify(repository).findRawEmployeeRefsByDivisionIds(List.of(17L), 4);
      verify(repository, never()).findEligibleEmployeeRefsByDivisionIds(List.of(17L), 4, true);
    }
  }
}
