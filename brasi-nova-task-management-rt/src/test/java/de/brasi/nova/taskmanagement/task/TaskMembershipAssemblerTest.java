package de.brasi.nova.taskmanagement.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.task.model.TaskMembershipModel;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Unit-Tests fuer {@link TaskMembershipAssembler}: Beteiligungszeilen je Person und Firma im Detail
 * der Aufgabe (Thema {@code tm-foreign-participant-picker}, Teil B).
 */
class TaskMembershipAssemblerTest {

  private static final long TASK_ID = 7L;
  private static final long TENANT_D_ID = 100L;
  private static final UUID TENANT_D_UUID = UUID.fromString("00000000-0000-0000-0000-00000000d000");
  private static final long FIRM_X_ID = 200L;
  private static final UUID FIRM_X_UUID = UUID.fromString("00000000-0000-0000-0000-00000000a000");
  private static final long FIRM_Y_ID = 300L;
  private static final UUID FIRM_Y_UUID = UUID.fromString("00000000-0000-0000-0000-00000000b000");
  private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID PERSON_A = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID PERSON_B = UUID.fromString("00000000-0000-0000-0000-000000000003");

  private FirmReadRepository firms;
  private TaskMembershipAssembler assembler;

  @BeforeEach
  void setUp() {
    firms = mock(FirmReadRepository.class);
    when(firms.findFirmsByIds(any()))
        .thenReturn(
            List.of(
                firm(TENANT_D_ID, TENANT_D_UUID, "Dienstleister GmbH"),
                firm(FIRM_X_ID, FIRM_X_UUID, "Xaver AG"),
                firm(FIRM_Y_ID, FIRM_Y_UUID, "Alpha KG")));
    assembler = new TaskMembershipAssembler(firms);
  }

  @Test
  @DisplayName("Nur Zeilen der Firma der Aufgabe: firmId und firmName von D, assignee je Zeile")
  void nur_firma_der_aufgabe() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(ACTOR, true, true, true, null), row(PERSON_A, false, false, true, null)),
            List.of(),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(
            new TaskMembershipModel(ACTOR, TENANT_D_UUID, "Dienstleister GmbH", true),
            new TaskMembershipModel(PERSON_A, TENANT_D_UUID, "Dienstleister GmbH", false));
  }

  @Test
  @DisplayName("D plus fremde Zeile: D zuerst, fremde Zeile mit Firma X; eine Firmenabfrage")
  void firma_der_aufgabe_plus_fremde_zeile() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(ACTOR, true, true, true, null)),
            List.of(foreign(PERSON_A, FIRM_X_ID, false, true, null)),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(
            new TaskMembershipModel(ACTOR, TENANT_D_UUID, "Dienstleister GmbH", true),
            new TaskMembershipModel(PERSON_A, FIRM_X_UUID, "Xaver AG", false));
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
    verify(firms, times(1)).findFirmsByIds(ids.capture());
    assertThat(ids.getValue()).containsExactlyInAnyOrder(TENANT_D_ID, FIRM_X_ID);
  }

  @Test
  @DisplayName("Dieselbe Person ueber D und X: zwei Eintraege, fremde Firmen nach Namen sortiert")
  void dieselbe_person_ueber_zwei_firmen() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(PERSON_A, false, false, true, null)),
            List.of(
                foreign(PERSON_A, FIRM_X_ID, false, true, null),
                foreign(PERSON_B, FIRM_Y_ID, true, true, null)),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(
            new TaskMembershipModel(PERSON_A, TENANT_D_UUID, "Dienstleister GmbH", false),
            new TaskMembershipModel(PERSON_B, FIRM_Y_UUID, "Alpha KG", true),
            new TaskMembershipModel(PERSON_A, FIRM_X_UUID, "Xaver AG", false));
  }

  @Test
  @DisplayName("Zustaendige: assignee true, auch ohne PARTICIPANT_FLAG und in fremder Firma")
  void zustaendige_mit_assignee_true() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(PERSON_A, false, true, false, null)),
            List.of(foreign(PERSON_B, FIRM_X_ID, true, false, null)),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .extracting(TaskMembershipModel::userRef, TaskMembershipModel::assignee)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(PERSON_A, true),
            org.assertj.core.groups.Tuple.tuple(PERSON_B, true));
  }

  @Test
  @DisplayName("Ausgetretene Zeilen (EXIT_KIND gesetzt) fehlen wie in participantIds und assignees")
  void ausgetretene_zeilen_fehlen() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(
                row(ACTOR, true, true, true, null),
                row(PERSON_A, false, true, true, ExitKind.HANDOVER)),
            List.of(foreign(PERSON_B, FIRM_X_ID, true, true, ExitKind.UNSUBSCRIBED)),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(new TaskMembershipModel(ACTOR, TENANT_D_UUID, "Dienstleister GmbH", true));
  }

  @Test
  @DisplayName(
      "Fremde Beteiligtenzeile des Anfragers in anderer Firma fehlt wie in participantIds;"
          + " seine Zeile in der Firma seiner Beteiligung bleibt")
  void fremde_zeile_des_anfragers_nach_participant_ids_regel() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(PERSON_A, true, true, true, null)),
            List.of(
                foreign(ACTOR, FIRM_X_ID, false, true, null),
                foreign(ACTOR, FIRM_Y_ID, false, true, null)),
            ACTOR,
            FIRM_X_ID,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(
            new TaskMembershipModel(PERSON_A, TENANT_D_UUID, "Dienstleister GmbH", true),
            new TaskMembershipModel(ACTOR, FIRM_X_UUID, "Xaver AG", false));
  }

  @Test
  @DisplayName("Unbekannte fremde Firma: firmId und firmName null, D behaelt seine UUID")
  void unbekannte_firma() {
    when(firms.findFirmsByIds(any())).thenReturn(List.of());

    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(ACTOR, true, true, true, null)),
            List.of(foreign(PERSON_A, FIRM_X_ID, false, true, null)),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result)
        .containsExactly(
            new TaskMembershipModel(ACTOR, TENANT_D_UUID, null, true),
            new TaskMembershipModel(PERSON_A, null, null, false));
  }

  @Test
  @DisplayName("Keine Zeilen: leere Liste ohne Firmenabfrage")
  void keine_zeilen() {
    final List<TaskMembershipModel> result =
        assembler.assemble(
            List.of(row(ACTOR, true, true, true, ExitKind.UNSUBSCRIBED)),
            List.of(),
            ACTOR,
            null,
            TENANT_D_ID,
            TENANT_D_UUID);

    assertThat(result).isEmpty();
    verify(firms, never()).findFirmsByIds(any());
  }

  private static TaskParticipant row(
      final UUID ref,
      final boolean creator,
      final boolean assignee,
      final boolean participant,
      final ExitKind exitKind) {
    final TaskParticipant p = new TaskParticipant();
    p.setTaskId(TASK_ID);
    p.setParticipantRef(ref);
    p.setParticipantKind(ParticipantKind.PERSON);
    p.setParticipantTenantId(TENANT_D_ID);
    p.setCreatorFlag(creator);
    p.setAssigneeFlag(assignee);
    p.setParticipantFlag(participant);
    p.setExitKind(exitKind);
    return p;
  }

  private static TaskParticipant foreign(
      final UUID ref,
      final long firmTenantId,
      final boolean assignee,
      final boolean participant,
      final ExitKind exitKind) {
    final TaskParticipant p = row(ref, false, assignee, participant, exitKind);
    p.setParticipantTenantId(firmTenantId);
    return p;
  }

  private static Firm firm(final long id, final UUID uuid, final String name) {
    final Firm firm = new Firm();
    firm.setId(id);
    firm.setUuid(uuid);
    firm.setName(name);
    return firm;
  }
}
