package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.security.liveauthz.EffectivePermissions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PersonFirmRuleTest {
  private static final UUID PERSON = UUID.randomUUID();
  private static final UUID FIRM = UUID.randomUUID();
  private static final UUID OTHER = UUID.randomUUID();

  @Test
  void membership_requires_exact_task_read_for_that_firm_or_global() {
    assertThat(PersonFirmRule.firms(response(List.of(), Map.of()))).isEmpty();
    assertThat(PersonFirmRule.firms(response(List.of(), Map.of(FIRM, List.of("TASK_READ")))))
        .isEmpty();
    assertThat(
            PersonFirmRule.firms(
                response(List.of(), Map.of(FIRM, List.of("task-management:task_read")))))
        .isEmpty();
    assertThat(
            PersonFirmRule.firms(
                response(List.of(), Map.of(OTHER, List.of(TaskManagementPermissions.TASK_READ)))))
        .isEmpty();
    assertThat(
            PersonFirmRule.firms(
                response(List.of(), Map.of(FIRM, List.of(TaskManagementPermissions.TASK_READ)))))
        .containsExactly(FIRM);
    assertThat(
            PersonFirmRule.firms(response(List.of(TaskManagementPermissions.TASK_READ), Map.of())))
        .containsExactly(FIRM);
    assertThat(
            PersonFirmRule.firms(
                new EffectivePermissions(
                    PERSON, 1, List.of(TaskManagementPermissions.TASK_READ), List.of(), Map.of())))
        .isEmpty();
  }

  @Test
  void incomplete_response_never_means_revocation() {
    for (final EffectivePermissions invalid :
        List.of(
            new EffectivePermissions(PERSON, 1, null, List.of(), Map.of()),
            new EffectivePermissions(PERSON, 1, List.of(), null, Map.of()),
            new EffectivePermissions(PERSON, 1, List.of(), List.of(), null),
            new EffectivePermissions(null, 1, List.of(), List.of(), Map.of()))) {
      assertThatThrownBy(() -> PersonFirmRule.firms(invalid))
          .isInstanceOf(PersonFirmFetchException.class);
    }
  }

  private EffectivePermissions response(
      final List<String> global, final Map<UUID, List<String>> grants) {
    return new EffectivePermissions(PERSON, 1, global, List.of(FIRM), grants);
  }
}
