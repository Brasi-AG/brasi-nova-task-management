package de.brasi.nova.taskmanagement.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import de.brasi.nova.taskmanagement.participant.ForeignParticipantPolicy;
import de.brasi.nova.taskmanagement.participant.UserStateService;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Test fuer {@link ForeignInboxScope} (Intake #153, Thema 5 Teil 2): Aufteilung der
 * Eigentuemer-Mandanten fremder Beteiligungen in laufende und beendete Beziehungen, Sentinel bei
 * leeren Listen, fail-closed ohne Kontext.
 */
class ForeignInboxScopeTest {

  private static final long X = 30L;
  private static final long D1 = 10L;
  private static final long D2 = 20L;
  private static final UUID X_UUID = UUID.fromString("00000000-0000-0000-0000-000000000030");
  private static final UUID USER = UUID.fromString("11111111-1111-1111-1111-111111111111");

  private final TaskParticipantQueryRepository participantQueryRepository =
      mock(TaskParticipantQueryRepository.class);
  private final ForeignParticipantPolicy policy = mock(ForeignParticipantPolicy.class);
  private final UserStateService userStateService = mock(UserStateService.class);
  private final ForeignInboxScope scope =
      new ForeignInboxScope(participantQueryRepository, policy, userStateService);

  @AfterEach
  void clearTenant() {
    TenantContextHolder.clear();
  }

  private static void inTenantX() {
    TenantContextHolder.setTenant(new TenantInfo(X_UUID, X));
  }

  @Test
  @DisplayName("laufende Beziehung -> Eigentuemer aktiv, beendet = Sentinel")
  void activeRelation() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1));
    when(policy.currentReason(D1, X)).thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).containsExactly(D1);
    assertThat(owners.endedOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
  }

  @Test
  @DisplayName("beendete Beziehung -> Eigentuemer beendet, aktiv = Sentinel")
  void endedRelation() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1));
    when(policy.currentReason(D1, X)).thenReturn(Optional.empty());

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    assertThat(owners.endedOwnerIds()).containsExactly(D1);
  }

  @Test
  @DisplayName("gemischt -> je Eigentuemer nach Policy aufgeteilt")
  void mixed() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1, D2));
    when(policy.currentReason(D1, X)).thenReturn(Optional.empty());
    when(policy.currentReason(D2, X)).thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).containsExactly(D2);
    assertThat(owners.endedOwnerIds()).containsExactly(D1);
  }

  @Test
  @DisplayName("keine fremden Beteiligungen -> beide Sentinel, Policy nicht gefragt")
  void noCandidates() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of());

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    assertThat(owners.endedOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    verifyNoInteractions(policy);
  }

  @Test
  @DisplayName("ohne Mandantenkontext -> beide Sentinel, keine Abfrage")
  void withoutTenantContext() {
    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    assertThat(owners.endedOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    verifyNoInteractions(participantQueryRepository, policy);
  }

  @Test
  @DisplayName(
      "Selbstheilung: aktive fremde Beteiligung ohne State in X -> State je Aufgabe in X angelegt,"
          + " vor der Rueckgabe, nur fuer laufende Eigentuemer")
  void missingStatesAreEnsuredForActiveOwners() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1, D2));
    when(policy.currentReason(D1, X)).thenReturn(Optional.empty());
    when(policy.currentReason(D2, X)).thenReturn(Optional.of(AdmissionReason.PROVIDER));
    when(participantQueryRepository.findForeignTaskIdsWithoutState(USER, List.of(D2)))
        .thenReturn(List.of(101L, 102L));

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(USER);

    assertThat(owners.activeOwnerIds()).containsExactly(D2);
    verify(participantQueryRepository).findForeignTaskIdsWithoutState(USER, List.of(D2));
    verify(userStateService).ensure(101L, USER, X, List.of());
    verify(userStateService).ensure(102L, USER, X, List.of());
  }

  @Test
  @DisplayName("Selbstheilung: alle States vorhanden -> nichts angelegt")
  void noMissingStatesWritesNothing() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1));
    when(policy.currentReason(D1, X)).thenReturn(Optional.of(AdmissionReason.PROVIDER));
    when(participantQueryRepository.findForeignTaskIdsWithoutState(USER, List.of(D1)))
        .thenReturn(List.of());

    scope.resolve(USER);

    verify(participantQueryRepository).findForeignTaskIdsWithoutState(USER, List.of(D1));
    verifyNoInteractions(userStateService);
  }

  @Test
  @DisplayName("Selbstheilung: nur beendete Beziehung -> weder Abfrage noch Anlage")
  void endedRelationDoesNotHeal() {
    inTenantX();
    when(participantQueryRepository.findForeignTaskTenantIds(USER)).thenReturn(List.of(D1));
    when(policy.currentReason(D1, X)).thenReturn(Optional.empty());

    scope.resolve(USER);

    verify(participantQueryRepository, never()).findForeignTaskIdsWithoutState(any(), any());
    verifyNoInteractions(userStateService);
  }

  @Test
  @DisplayName("ohne userRef -> beide Sentinel, keine Abfrage")
  void withoutUserRef() {
    inTenantX();

    final ForeignInboxScope.ForeignOwners owners = scope.resolve(null);

    assertThat(owners.activeOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    assertThat(owners.endedOwnerIds()).isEqualTo(ForeignInboxScope.NONE);
    verifyNoInteractions(participantQueryRepository, policy);
  }
}
