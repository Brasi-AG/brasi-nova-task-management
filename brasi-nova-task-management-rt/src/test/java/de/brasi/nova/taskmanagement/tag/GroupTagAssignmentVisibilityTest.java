package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.repository.GroupTagAssignmentRow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Tests fuer {@link GroupTagAssignmentVisibility} (Anzeige-Filter, Intake #153 Thema 4 und
 * Thema 6: setzende Firma und Mandant der Aufgabe).
 */
class GroupTagAssignmentVisibilityTest {

  private static final long VIEWER = 42L;
  private static final long OWNER = 7L;
  private static final long OTHER_FIRM = 99L;
  private static final long PROVIDER = 61L;
  private static final UUID TAG_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID TAG_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

  private final TagVisibilityPolicy policy = mock(TagVisibilityPolicy.class);

  @BeforeEach
  void setUp() {
    // Die Methode holt die Regel fuer den Aufruf; der Mock liefert sich selbst (default-Methode).
    when(policy.scoped()).thenReturn(policy);
  }

  @Test
  @DisplayName("Leere Zeilen: nichts ausgeblendet, Policy nicht gefragt")
  void emptyRowsHideNothing() {
    assertThat(
            GroupTagAssignmentVisibility.hiddenTagUuidsByTask(List.of(), policy, VIEWER, VIEWER))
        .isEmpty();
    verify(policy, never()).isAssignmentVisible(anyLong(), anyLong(), anyLong(), anyLong());
  }

  @Test
  @DisplayName("Sichtbare Verbund-Zuordnung bleibt, unsichtbare wird ausgeblendet")
  void hidesOnlyInvisibleAssignments() {
    when(policy.isAssignmentVisible(OWNER, VIEWER, VIEWER, VIEWER)).thenReturn(true);
    when(policy.isAssignmentVisible(OWNER, OTHER_FIRM, VIEWER, VIEWER)).thenReturn(false);

    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(
                new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, VIEWER),
                new GroupTagAssignmentRow(1L, 11L, TAG_B, OWNER, OTHER_FIRM)),
            policy,
            VIEWER,
            VIEWER);

    assertThat(hidden).containsOnlyKeys(1L);
    assertThat(hidden.get(1L)).containsExactly(TAG_B);
  }

  @Test
  @DisplayName("Eigener Pfad: ohne setzende Firma gilt der Mandant der Aufgabe (= aktiver Mandant)")
  void missingSettingFirmFallsBackToViewer() {
    when(policy.isAssignmentVisible(OWNER, VIEWER, VIEWER, VIEWER)).thenReturn(true);

    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, null)),
            policy,
            VIEWER,
            VIEWER);

    assertThat(hidden).isEmpty();
  }

  @Test
  @DisplayName(
      "Thema 6: Altbestand ohne setzende Firma gilt als vom Mandanten der Aufgabe gesetzt, nicht"
          + " vom Betrachter")
  void legacyNullSettingFirmCountsAsTaskTenant() {
    when(policy.isAssignmentVisible(OWNER, PROVIDER, VIEWER, PROVIDER)).thenReturn(true);

    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, null)),
            policy,
            VIEWER,
            PROVIDER);

    assertThat(hidden).isEmpty();
    verify(policy).isAssignmentVisible(OWNER, PROVIDER, VIEWER, PROVIDER);
    verify(policy, never()).isAssignmentVisible(OWNER, VIEWER, VIEWER, PROVIDER);
  }

  @Test
  @DisplayName(
      "Thema 6: fremder Betrachter sieht die Zuordnungen des Dienstleisters, andere bleiben"
          + " ausgeblendet")
  void foreignViewerSeesProviderRows() {
    when(policy.isAssignmentVisible(OWNER, PROVIDER, VIEWER, PROVIDER)).thenReturn(true);
    when(policy.isAssignmentVisible(OWNER, OTHER_FIRM, VIEWER, PROVIDER)).thenReturn(false);

    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(
                new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, PROVIDER),
                new GroupTagAssignmentRow(1L, 11L, TAG_B, OWNER, OTHER_FIRM)),
            policy,
            VIEWER,
            PROVIDER);

    assertThat(hidden).containsOnlyKeys(1L);
    assertThat(hidden.get(1L)).containsExactly(TAG_B);
  }

  @Test
  @DisplayName("Ohne aktiven Mandanten werden alle Verbund-Zuordnungen ausgeblendet")
  void missingViewerHidesAll() {
    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(
                new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, VIEWER),
                new GroupTagAssignmentRow(2L, 11L, TAG_B, OWNER, VIEWER)),
            policy,
            null,
            PROVIDER);

    assertThat(hidden).containsOnlyKeys(1L, 2L);
    verify(policy, never()).isAssignmentVisible(anyLong(), anyLong(), anyLong(), anyLong());
  }

  @Test
  @DisplayName("Ohne Mandanten der Aufgabe werden alle Verbund-Zuordnungen ausgeblendet")
  void missingTaskTenantHidesAll() {
    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            List.of(new GroupTagAssignmentRow(1L, 10L, TAG_A, OWNER, VIEWER)),
            policy,
            VIEWER,
            null);

    assertThat(hidden).containsOnlyKeys(1L);
    verify(policy, never()).isAssignmentVisible(anyLong(), anyLong(), anyLong(), anyLong());
  }

  @Test
  @DisplayName("visibleOwnerIds: nur sichtbare Eigentuemer plus global, aufsteigend, Regel einmal")
  void visibleOwnerIdsKeepsVisibleOwnersAndGlobal() {
    when(policy.isAssignmentVisible(OWNER, VIEWER, VIEWER, VIEWER)).thenReturn(true);
    when(policy.isAssignmentVisible(OTHER_FIRM, VIEWER, VIEWER, VIEWER)).thenReturn(false);

    final List<Long> visible =
        GroupTagAssignmentVisibility.visibleOwnerIds(
            List.of(OTHER_FIRM, OWNER, OWNER), policy, VIEWER);

    assertThat(visible).containsExactly(TagVisibilityPolicy.GLOBAL_OWNER, OWNER);
    verify(policy).scoped();
  }

  @Test
  @DisplayName("visibleOwnerIds: ohne Eigentuemer nur global, Policy nicht gefragt")
  void visibleOwnerIdsWithoutOwnersIsGlobalOnly() {
    assertThat(GroupTagAssignmentVisibility.visibleOwnerIds(List.of(), policy, VIEWER))
        .containsExactly(TagVisibilityPolicy.GLOBAL_OWNER);
    verify(policy, never()).isAssignmentVisible(anyLong(), anyLong(), anyLong(), anyLong());
  }

  @Test
  @DisplayName("visibleOwnerIds: ohne aktiven Mandanten nur global (fail-closed)")
  void visibleOwnerIdsWithoutViewerIsGlobalOnly() {
    assertThat(GroupTagAssignmentVisibility.visibleOwnerIds(List.of(OWNER), policy, null))
        .containsExactly(TagVisibilityPolicy.GLOBAL_OWNER);
    verify(policy, never()).isAssignmentVisible(anyLong(), anyLong(), anyLong(), anyLong());
  }
}
