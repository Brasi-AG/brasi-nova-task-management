package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import de.brasi.nova.taskmanagement.firmrelation.CorporateGroupGraph.Edge;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Prueft {@link CorporateGroupGraph} (Intake #153, Thema 2): oberste Mutter ueber mehrere Ebenen,
 * mehrere Muetter, Firma ohne Mutter, Gueltigkeit beim Lesen, Auswahl der Zeile je Kante und
 * Zykluserkennung. Alle UUIDs sind fest, keine zufaellige Sortierung.
 */
class CorporateGroupGraphTest {

  private static final UUID GRAND = UUID.fromString("00000153-0000-0000-0000-00000000000a");
  private static final UUID MOTHER = UUID.fromString("00000153-0000-0000-0000-00000000000b");
  private static final UUID GRANDCHILD = UUID.fromString("00000153-0000-0000-0000-00000000000c");
  private static final UUID OTHER_MOTHER = UUID.fromString("00000153-0000-0000-0000-00000000000d");
  private static final UUID LONELY = UUID.fromString("00000153-0000-0000-0000-00000000000e");

  private static final UUID EDGE_1 = UUID.fromString("00000153-0000-0000-eeee-000000000001");
  private static final UUID EDGE_2 = UUID.fromString("00000153-0000-0000-eeee-000000000002");
  private static final UUID EDGE_3 = UUID.fromString("00000153-0000-0000-eeee-000000000003");

  private static final LocalDate DAY = LocalDate.of(2026, 12, 4);
  private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 1, 8, 0);
  private static final LocalDateTime T2 = LocalDateTime.of(2026, 12, 2, 8, 0);

  @Test
  @DisplayName("drei Ebenen: die Enkelin liefert die oberste Mutter")
  void three_levels_grandchild_has_top_parent() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, null, null),
                edge(EDGE_2, MOTHER, GRANDCHILD, null, null)));

    assertThat(graph.topParents(GRANDCHILD, DAY)).containsExactly(GRAND);
    assertThat(graph.topParents(MOTHER, DAY)).containsExactly(GRAND);
    assertThat(graph.shareTopParent(GRANDCHILD, MOTHER, DAY)).isTrue();
  }

  @Test
  @DisplayName("zwei Muetter: beide sind oberste Muetter")
  void two_mothers_both_returned() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, MOTHER, GRANDCHILD, null, null),
                edge(EDGE_2, OTHER_MOTHER, GRANDCHILD, null, null)));

    assertThat(graph.topParents(GRANDCHILD, DAY)).containsExactlyInAnyOrder(MOTHER, OTHER_MOTHER);
    assertThat(graph.shareTopParent(GRANDCHILD, OTHER_MOTHER, DAY)).isTrue();
    assertThat(graph.shareTopParent(MOTHER, OTHER_MOTHER, DAY)).isFalse();
  }

  @Test
  @DisplayName("ohne Mutter: die Firma ist ihre eigene oberste Mutter")
  void without_mother_firm_is_itself() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(List.of(edge(EDGE_1, GRAND, MOTHER, null, null)));

    assertThat(graph.topParents(LONELY, DAY)).containsExactly(LONELY);
    assertThat(graph.topParents(GRAND, DAY)).containsExactly(GRAND);
    assertThat(graph.shareTopParent(LONELY, GRAND, DAY)).isFalse();
  }

  @Test
  @DisplayName("abgelaufene Kante zaehlt nach dem Ablauf nicht mehr, ohne neues Ereignis")
  void expired_edge_no_longer_counts() {
    final LocalDate end = LocalDate.of(2026, 12, 31);
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(List.of(edge(EDGE_1, MOTHER, GRANDCHILD, null, end)));

    assertThat(graph.topParents(GRANDCHILD, end)).as("Ende eingeschlossen").containsExactly(MOTHER);
    assertThat(graph.topParents(GRANDCHILD, end.plusDays(1))).containsExactly(GRANDCHILD);
  }

  @Test
  @DisplayName("je Kante gilt die Zeile mit hoechster Version, bei Gleichstand der spaetere Abruf")
  void newest_row_per_edge_wins() {
    final Edge oldActive =
        new Edge(EDGE_1, MOTHER, GRANDCHILD, true, "ACTIVE", null, null, 3, T2, 1L, 11L);
    final Edge newerDeactivated =
        new Edge(EDGE_1, MOTHER, GRANDCHILD, true, "DEACTIVE", null, null, 4, T1, 2L, 12L);
    final Edge sameVersionLaterMissing =
        new Edge(EDGE_2, OTHER_MOTHER, MOTHER, false, "ACTIVE", null, null, 2, T2, 2L, 22L);
    final Edge sameVersionEarlierActive =
        new Edge(EDGE_2, OTHER_MOTHER, MOTHER, true, "ACTIVE", null, null, 2, T1, 1L, 21L);

    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                oldActive, newerDeactivated, sameVersionEarlierActive, sameVersionLaterMissing));

    assertThat(graph.topParents(GRANDCHILD, DAY)).containsExactly(GRANDCHILD);
    assertThat(graph.topParents(MOTHER, DAY)).containsExactly(MOTHER);
  }

  @Test
  @DisplayName("Zyklus ueber eine Kante wird an einem Gueltig-ab-Stichtag erkannt")
  void cycle_through_edge_detected_at_valid_from() {
    final LocalDate from = LocalDate.of(2027, 1, 1);
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, null, null),
                edge(EDGE_2, MOTHER, GRANDCHILD, null, null),
                edge(EDGE_3, GRANDCHILD, GRAND, from, null)));

    assertThat(graph.findCycleThrough(Set.of(EDGE_3)))
        .hasValueSatisfying(cycle -> assertThat(cycle).contains(GRAND, MOTHER, GRANDCHILD));
    assertThat(graph.topParents(GRANDCHILD, DAY))
        .as("vor dem Stichtag kein Zyklus")
        .containsExactly(GRAND);
    assertThat(graph.topParents(GRANDCHILD, from)).as("Zyklus toleriert").isNotEmpty();
  }

  @Test
  @DisplayName("Zyklus ueber offene geprueft Kante beginnt am Gueltig-ab einer anderen Kante")
  void cycle_starts_at_valid_from_of_other_edge_inside_window() {
    final LocalDate from = LocalDate.of(2027, 1, 1);
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, null, null),
                edge(EDGE_2, MOTHER, GRANDCHILD, null, null),
                edge(EDGE_3, GRANDCHILD, GRAND, from, null)));

    assertThat(graph.findCycleThrough(Set.of(EDGE_1)))
        .hasValueSatisfying(cycle -> assertThat(cycle).contains(GRAND, MOTHER, GRANDCHILD));
  }

  @Test
  @DisplayName("Kein Zyklus, wenn die Fenster der Kanten sich nicht ueberschneiden")
  void no_cycle_when_windows_do_not_overlap() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, null, LocalDate.of(2026, 12, 31)),
                edge(EDGE_2, MOTHER, GRANDCHILD, null, null),
                edge(EDGE_3, GRANDCHILD, GRAND, LocalDate.of(2027, 1, 1), null)));

    assertThat(graph.findCycleThrough(Set.of(EDGE_1, EDGE_3))).isEmpty();
    assertThat(graph.findCycleThrough(Set.of(EDGE_3))).isEmpty();
  }

  @Test
  @DisplayName(
      "Gleichstand in Version und Abrufzeit: der kleinere Mandant gewinnt, unabhaengig von der"
          + " Lesereihenfolge")
  void tie_on_version_and_fetch_lower_tenant_wins_in_any_order() {
    final Edge tenant561 =
        new Edge(EDGE_1, MOTHER, GRANDCHILD, true, "ACTIVE", null, null, 2, T1, 561L, 20L);
    final Edge tenant562 =
        new Edge(EDGE_1, OTHER_MOTHER, GRANDCHILD, true, "ACTIVE", null, null, 2, T1, 562L, 10L);

    final CorporateGroupGraph tenantOrder = CorporateGroupGraph.of(List.of(tenant561, tenant562));
    final CorporateGroupGraph idOrder = CorporateGroupGraph.of(List.of(tenant562, tenant561));

    assertThat(tenantOrder.effectiveRow(EDGE_1)).contains(tenant561);
    assertThat(idOrder.effectiveRow(EDGE_1)).contains(tenant561);
    assertThat(CorporateGroupGraph.effectiveRowOf(List.of(tenant562, tenant561)))
        .contains(tenant561);
    assertThat(idOrder.topParents(GRANDCHILD, DAY)).containsExactly(MOTHER);
  }

  @Test
  @DisplayName("Gleichstand im selben Mandanten: die kleinere ID gewinnt, eine neue Zeile zuletzt")
  void tie_in_same_tenant_lower_id_wins_new_row_last() {
    final Edge lowId =
        new Edge(EDGE_1, MOTHER, GRANDCHILD, true, "ACTIVE", null, null, 2, T1, 561L, 5L);
    final Edge highId =
        new Edge(EDGE_1, OTHER_MOTHER, GRANDCHILD, true, "ACTIVE", null, null, 2, T1, 561L, 9L);
    final Edge unsaved =
        new Edge(EDGE_1, GRAND, GRANDCHILD, true, "ACTIVE", null, null, 2, T1, 561L, null);

    assertThat(CorporateGroupGraph.effectiveRowOf(List.of(unsaved, highId, lowId))).contains(lowId);
    assertThat(CorporateGroupGraph.effectiveRowOf(List.of(unsaved, highId))).contains(highId);
  }

  @Test
  @DisplayName("Zyklus nur im Teilfenster: Ueberschneidung beginnt am Gueltig-ab einer Pfadkante")
  void cycle_only_in_partial_window_detected() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 6, 30)),
                edge(EDGE_2, MOTHER, GRANDCHILD, null, null),
                edge(
                    EDGE_3,
                    GRANDCHILD,
                    GRAND,
                    LocalDate.of(2027, 1, 1),
                    LocalDate.of(2027, 4, 30))));

    assertThat(graph.findCycleThrough(Set.of(EDGE_3)))
        .hasValueSatisfying(cycle -> assertThat(cycle).containsExactly(GRAND, MOTHER, GRANDCHILD));
    assertThat(graph.findCycleThrough(Set.of(EDGE_1))).isPresent();
    assertThat(graph.findCycleThrough(Set.of(EDGE_2))).isPresent();
  }

  @Test
  @DisplayName(
      "Kein Zyklus, wenn jede Pfadkante das Fenster der neuen Kante schneidet, die Pfadkanten"
          + " untereinander aber keinen gemeinsamen Tag haben")
  void no_cycle_when_path_edges_share_no_common_day() {
    final CorporateGroupGraph graph =
        CorporateGroupGraph.of(
            List.of(
                edge(EDGE_1, GRAND, MOTHER, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31)),
                edge(EDGE_2, MOTHER, GRANDCHILD, LocalDate.of(2027, 6, 1), null),
                edge(
                    EDGE_3,
                    GRANDCHILD,
                    GRAND,
                    LocalDate.of(2027, 1, 1),
                    LocalDate.of(2027, 12, 31))));

    assertThat(graph.findCycleThrough(Set.of(EDGE_3))).isEmpty();
    assertThat(graph.findCycleThrough(Set.of(EDGE_1, EDGE_2, EDGE_3))).isEmpty();
  }

  @Test
  @DisplayName(
      "Last: 20000 fremde Kanten mit verschiedenen Gueltig-ab-Daten verlangsamen die Pruefung nicht")
  void many_unrelated_valid_from_dates_stay_fast() {
    final List<Edge> rows = new ArrayList<>();
    rows.add(edge(EDGE_1, GRAND, MOTHER, null, null));
    rows.add(edge(EDGE_2, MOTHER, GRANDCHILD, null, null));
    rows.add(edge(EDGE_3, GRANDCHILD, GRAND, null, null));
    final LocalDate base = LocalDate.of(2000, 1, 1);
    for (int i = 0; i < 20_000; i++) {
      rows.add(
          edge(
              new UUID(0x153L, i),
              new UUID(0x154L, i),
              new UUID(0x154L, i + 1),
              base.plusDays(i),
              null));
    }
    final CorporateGroupGraph graph = CorporateGroupGraph.of(rows);

    assertTimeout(
        Duration.ofSeconds(2),
        () -> {
          assertThat(graph.findCycleThrough(Set.of(EDGE_3))).isPresent();
          assertThat(graph.findCycleThrough(Set.of(new UUID(0x153L, 19_999)))).isEmpty();
        });
  }

  private static Edge edge(
      final UUID edgeRef,
      final UUID parent,
      final UUID child,
      final LocalDate validFrom,
      final LocalDate validTo) {
    return new Edge(edgeRef, parent, child, true, "ACTIVE", validFrom, validTo, 1, T1, 1L, null);
  }
}
