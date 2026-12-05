package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.firmrelation.CorporateGroupGraph;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Unit-Tests fuer {@link GroupTagVisibilityPolicy} (gemockt, kein DB-Zugriff).
 *
 * <p>Beweist: globaler Eigentuemer (0) ohne Abfrage sichtbar; Verbund-Tags nur bei gemeinsamer
 * oberster Mutter am Stichtag; Eigentuemer bei Anlage = kleinste ID der obersten Muetter; fehlt die
 * Projektion (Bean), bleiben Verbund-Tags unsichtbar und es gibt keinen Eigentuemer.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GroupTagVisibilityPolicyTest {

  private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);
  private static final Clock CLOCK =
      Clock.fixed(TODAY.atStartOfDay(ZONE).plusHours(10).toInstant(), ZONE);

  private static final long OWNER_ID = 10L;
  private static final long FIRM_ID = 20L;
  private static final long VIEWER_ID = 30L;
  private static final long SETTING_FIRM_ID = 40L;
  private static final UUID OWNER_UUID = UUID.fromString("00000000-0000-0000-0000-000000000010");
  private static final UUID FIRM_UUID = UUID.fromString("00000000-0000-0000-0000-000000000020");
  private static final UUID VIEWER_UUID = UUID.fromString("00000000-0000-0000-0000-000000000030");
  private static final UUID TOP_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final UUID TOP_B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
  private static final long FOREIGN_ID = 50L;
  private static final UUID FOREIGN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000050");
  private static final UUID EDGE_OWNER_FIRM =
      UUID.fromString("00000000-0000-0000-0000-0000000000e1");
  private static final UUID EDGE_OWNER_VIEWER =
      UUID.fromString("00000000-0000-0000-0000-0000000000e2");

  @Mock private FirmRelationReadService readService;
  @Mock private FirmReadRepository firms;
  @Mock private ObjectProvider<FirmRelationReadService> readServiceProvider;

  private GroupTagVisibilityPolicy policy;

  @BeforeEach
  void setUp() {
    when(readServiceProvider.getIfAvailable()).thenReturn(readService);
    when(firms.findUuidByTenantId(OWNER_ID)).thenReturn(Optional.of(OWNER_UUID));
    when(firms.findUuidByTenantId(FIRM_ID)).thenReturn(Optional.of(FIRM_UUID));
    when(firms.findUuidByTenantId(VIEWER_ID)).thenReturn(Optional.of(VIEWER_UUID));
    policy = new GroupTagVisibilityPolicy(readServiceProvider, firms, CLOCK);
  }

  @Test
  @DisplayName("Eigentuemer 0 (global): waehlbar und sichtbar ohne jede Abfrage")
  void globalOwnerWithoutLookup() {
    final long global = TagVisibilityPolicy.GLOBAL_OWNER;

    assertThat(policy.isSelectable(global, FIRM_ID)).isTrue();
    assertThat(policy.isAssignmentVisible(global, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID)).isTrue();
    verifyNoInteractions(readService, firms, readServiceProvider);
  }

  @Test
  @DisplayName("Gemeinsame oberste Mutter am Stichtag: waehlbar")
  void sharedTopParentIsSelectable() {
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(true);

    assertThat(policy.isSelectable(OWNER_ID, FIRM_ID)).isTrue();
  }

  @Test
  @DisplayName("Keine gemeinsame oberste Mutter: nicht waehlbar")
  void foreignGroupIsNotSelectable() {
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(false);

    assertThat(policy.isSelectable(OWNER_ID, FIRM_ID)).isFalse();
  }

  @Test
  @DisplayName("Zuordnung sichtbar: Regel mit der betrachtenden Firma, setzende Firma egal")
  void assignmentVisibilityUsesViewer() {
    when(readService.shareTopParent(OWNER_UUID, VIEWER_UUID, TODAY)).thenReturn(true);

    assertThat(policy.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isTrue();
    verify(firms, never()).findUuidByTenantId(SETTING_FIRM_ID);
  }

  @Test
  @DisplayName("Zuordnung unsichtbar, wenn die betrachtende Firma nicht im Verbund ist")
  void assignmentInvisibleForForeignViewer() {
    when(readService.shareTopParent(OWNER_UUID, VIEWER_UUID, TODAY)).thenReturn(false);

    assertThat(policy.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isFalse();
  }

  @Test
  @DisplayName(
      "Thema 6: Verbund-Tag, den der Dienstleister (S = T = D) gesetzt hat, sieht der fremde"
          + " Betrachter X")
  void providerSetGroupTagVisibleForForeignViewer() {
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    when(readService.shareTopParent(OWNER_UUID, FOREIGN_UUID, TODAY)).thenReturn(false);
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(true);

    assertThat(policy.isAssignmentVisible(OWNER_ID, FIRM_ID, FOREIGN_ID, FIRM_ID)).isTrue();
  }

  @Test
  @DisplayName(
      "Thema 6: Verbund-Tag, den die fremde Firma X gesetzt hat, sieht der Dienstleister D nicht")
  void foreignSetGroupTagHiddenForProvider() {
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    when(readService.shareTopParent(OWNER_UUID, FOREIGN_UUID, TODAY)).thenReturn(true);
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(false);

    assertThat(policy.isAssignmentVisible(OWNER_ID, FOREIGN_ID, FIRM_ID, FIRM_ID)).isFalse();
    verify(readService, never()).shareTopParent(OWNER_UUID, FOREIGN_UUID, TODAY);
  }

  @Test
  @DisplayName(
      "Thema 6: Dienstleister D nicht mehr im Verbund des Eigentuemers -> auch X sieht den Tag"
          + " nicht")
  void providerTagHiddenForForeignWhenProviderLostGroup() {
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    when(readService.shareTopParent(OWNER_UUID, FOREIGN_UUID, TODAY)).thenReturn(false);
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(false);

    assertThat(policy.isAssignmentVisible(OWNER_ID, FIRM_ID, FOREIGN_ID, FIRM_ID)).isFalse();
  }

  @Test
  @DisplayName(
      "Thema 6: eigener Pfad (Betrachter = Mandant der Aufgabe) wie bisher, setzende Firma egal")
  void ownPathUnchanged() {
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    when(readService.shareTopParent(OWNER_UUID, FIRM_UUID, TODAY)).thenReturn(true);
    when(readService.shareTopParent(OWNER_UUID, FOREIGN_UUID, TODAY)).thenReturn(false);

    assertThat(policy.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, FIRM_ID, FIRM_ID)).isTrue();
    assertThat(policy.isAssignmentVisible(OWNER_ID, FIRM_ID, FIRM_ID, FIRM_ID)).isTrue();
    assertThat(policy.isAssignmentVisible(OWNER_ID, FOREIGN_ID, FIRM_ID, FIRM_ID)).isTrue();
    assertThat(policy.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, FOREIGN_ID, FOREIGN_ID))
        .isFalse();
    assertThat(policy.isAssignmentVisible(OWNER_ID, FOREIGN_ID, FOREIGN_ID, FOREIGN_ID)).isFalse();
    verify(firms, never()).findUuidByTenantId(SETTING_FIRM_ID);
  }

  @Test
  @DisplayName("Unbekannte Firma (keine UUID): nicht waehlbar, Projektion nicht befragt")
  void unknownFirmIsNotSelectable() {
    when(firms.findUuidByTenantId(99L)).thenReturn(Optional.empty());

    assertThat(policy.isSelectable(OWNER_ID, 99L)).isFalse();
    verify(readService, never()).shareTopParent(any(), any(), any());
  }

  @Test
  @DisplayName("ownerFor: zwei oberste Muetter -> kleinste PROD_FIRMA.ID")
  void ownerForPicksSmallestTopParentId() {
    when(readService.topParents(FIRM_UUID, TODAY)).thenReturn(Set.of(TOP_A, TOP_B));
    when(firms.findTenantIdByUuid(TOP_A)).thenReturn(Optional.of(42L));
    when(firms.findTenantIdByUuid(TOP_B)).thenReturn(Optional.of(7L));

    assertThat(policy.ownerFor(FIRM_ID)).contains(7L);
  }

  @Test
  @DisplayName("ownerFor: Firma ohne Mutter ist selbst oberste Mutter")
  void ownerForFirmWithoutParentIsItself() {
    when(readService.topParents(FIRM_UUID, TODAY)).thenReturn(Set.of(FIRM_UUID));
    when(firms.findTenantIdByUuid(FIRM_UUID)).thenReturn(Optional.of(FIRM_ID));

    assertThat(policy.ownerFor(FIRM_ID)).contains(FIRM_ID);
  }

  @Test
  @DisplayName("ownerFor: oberste Muetter nicht in PROD_FIRMA -> leer")
  void ownerForUnresolvableTopParentsIsEmpty() {
    when(readService.topParents(FIRM_UUID, TODAY)).thenReturn(Set.of(TOP_A));
    when(firms.findTenantIdByUuid(TOP_A)).thenReturn(Optional.empty());

    assertThat(policy.ownerFor(FIRM_ID)).isEmpty();
  }

  @Test
  @DisplayName("ownerFor: unbekannte Firma -> leer, Projektion nicht befragt")
  void ownerForUnknownFirmIsEmpty() {
    when(firms.findUuidByTenantId(99L)).thenReturn(Optional.empty());

    assertThat(policy.ownerFor(99L)).isEmpty();
    verify(readService, never()).topParents(any(), any());
  }

  @Test
  @DisplayName("Ohne Projektions-Bean: Verbund-Tags unsichtbar, kein Eigentuemer, global bleibt")
  void missingReadServiceIsFailClosed() {
    when(readServiceProvider.getIfAvailable()).thenReturn(null);

    assertThat(policy.isSelectable(OWNER_ID, FIRM_ID)).isFalse();
    assertThat(policy.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isFalse();
    assertThat(policy.ownerFor(FIRM_ID)).isEmpty();
    assertThat(policy.isSelectable(TagVisibilityPolicy.GLOBAL_OWNER, FIRM_ID)).isTrue();
    verifyNoInteractions(readService);
  }

  @Test
  @DisplayName("scoped(): Graph und Firmen-UUIDs je Aufruf nur einmal gelesen, Ergebnis wie sonst")
  void scopedReadsGraphAndFirmRefsOnce() {
    when(readService.graph()).thenReturn(CorporateGroupGraph.of(ownerGraph()));
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    final TagVisibilityPolicy scoped = policy.scoped();

    assertThat(scoped.isSelectable(OWNER_ID, FIRM_ID)).isTrue();
    assertThat(scoped.isSelectable(OWNER_ID, FIRM_ID)).isTrue();
    assertThat(scoped.isSelectable(OWNER_ID, VIEWER_ID)).isTrue();
    assertThat(scoped.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isTrue();
    assertThat(scoped.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, FIRM_ID, FIRM_ID)).isTrue();
    assertThat(scoped.isSelectable(FOREIGN_ID, FIRM_ID)).isFalse();
    assertThat(scoped.isAssignmentVisible(FOREIGN_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isFalse();

    verify(readService, times(1)).graph();
    verify(readService, never()).shareTopParent(any(), any(), any());
    verify(firms, times(1)).findUuidByTenantId(OWNER_ID);
    verify(firms, times(1)).findUuidByTenantId(FIRM_ID);
    verify(firms, times(1)).findUuidByTenantId(VIEWER_ID);
    verify(firms, times(1)).findUuidByTenantId(FOREIGN_ID);
  }

  @Test
  @DisplayName(
      "Thema 6, scoped(): setzende Firma und Mandant der Aufgabe ausgewertet, Graph nur einmal"
          + " gelesen")
  void scopedEvaluatesSettingFirmAndTaskTenantWithOneGraphRead() {
    when(readService.graph()).thenReturn(CorporateGroupGraph.of(ownerGraph()));
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    final TagVisibilityPolicy scoped = policy.scoped();

    // Dienstleister FIRM (= Mandant der Aufgabe) hat gesetzt, fremder Betrachter FOREIGN: sichtbar.
    assertThat(scoped.isAssignmentVisible(OWNER_ID, FIRM_ID, FOREIGN_ID, FIRM_ID)).isTrue();
    // Andere Firma als der Mandant der Aufgabe hat gesetzt, Betrachter ausserhalb: unsichtbar.
    assertThat(scoped.isAssignmentVisible(OWNER_ID, VIEWER_ID, FOREIGN_ID, FIRM_ID)).isFalse();
    // Fremde Firma FIRM hat auf einer Aufgabe von FOREIGN gesetzt, Betrachter FOREIGN: unsichtbar.
    assertThat(scoped.isAssignmentVisible(OWNER_ID, FIRM_ID, FOREIGN_ID, FOREIGN_ID)).isFalse();
    // Eigener Pfad wie bisher.
    assertThat(scoped.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isTrue();

    verify(readService, times(1)).graph();
    verify(readService, never()).shareTopParent(any(), any(), any());
    verify(firms, times(1)).findUuidByTenantId(OWNER_ID);
    verify(firms, times(1)).findUuidByTenantId(FIRM_ID);
    verify(firms, times(1)).findUuidByTenantId(FOREIGN_ID);
    verify(firms, never()).findUuidByTenantId(SETTING_FIRM_ID);
  }

  @Test
  @DisplayName(
      "scoped(): Index der obersten Muetter je Aufruf einmal gebaut, Ergebnis wie die"
          + " Einzelpruefung des Graphen")
  void scopedBuildsTopParentIndexOnceAndMatchesSingleChecks() {
    final CorporateGroupGraph plain = CorporateGroupGraph.of(ownerGraph());
    final CorporateGroupGraph graph = spy(CorporateGroupGraph.of(ownerGraph()));
    when(readService.graph()).thenReturn(graph);
    when(firms.findUuidByTenantId(FOREIGN_ID)).thenReturn(Optional.of(FOREIGN_UUID));
    final TagVisibilityPolicy scoped = policy.scoped();
    final long[] ids = {OWNER_ID, FIRM_ID, VIEWER_ID, FOREIGN_ID};
    final UUID[] uuids = {OWNER_UUID, FIRM_UUID, VIEWER_UUID, FOREIGN_UUID};

    // Viele Pruefungen (wie eine Liste mit vielen Tags) ueber wenige Firmen, alle Paare.
    for (int round = 0; round < 25; round++) {
      for (int owner = 0; owner < ids.length; owner++) {
        for (int viewer = 0; viewer < ids.length; viewer++) {
          assertThat(scoped.isSelectable(ids[owner], ids[viewer]))
              .as("Eigentuemer " + ids[owner] + ", Betrachter " + ids[viewer])
              .isEqualTo(plain.shareTopParent(uuids[owner], uuids[viewer], TODAY));
        }
      }
    }

    verify(readService, times(1)).graph();
    verify(graph, times(1)).topParentIndex(TODAY);
    verify(graph, never()).topParents(any(), any());
    verify(graph, never()).shareTopParent(any(), any(), any());
  }

  @Test
  @DisplayName("scoped(): kein Cache ueber den Aufruf hinaus, jede Regel liest den Graphen neu")
  void scopedInstancesDoNotShareTheGraph() {
    when(readService.graph()).thenReturn(CorporateGroupGraph.of(ownerGraph()));

    assertThat(policy.scoped().isSelectable(OWNER_ID, FIRM_ID)).isTrue();
    assertThat(policy.scoped().isSelectable(OWNER_ID, FIRM_ID)).isTrue();

    verify(readService, times(2)).graph();
  }

  @Test
  @DisplayName("scoped(): globale Eigentuemer ohne Abfrage, der Graph wird nicht gelesen")
  void scopedGlobalOwnerWithoutLookup() {
    final TagVisibilityPolicy scoped = policy.scoped();
    final long global = TagVisibilityPolicy.GLOBAL_OWNER;

    assertThat(scoped.isSelectable(global, FIRM_ID)).isTrue();
    assertThat(scoped.isAssignmentVisible(global, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID)).isTrue();
    verifyNoInteractions(readService, firms, readServiceProvider);
  }

  @Test
  @DisplayName("scoped(): unbekannte Firma nicht waehlbar, ohne Graph, Suche nur einmal")
  void scopedUnknownFirmReadsNoGraph() {
    when(firms.findUuidByTenantId(99L)).thenReturn(Optional.empty());
    final TagVisibilityPolicy scoped = policy.scoped();

    assertThat(scoped.isSelectable(OWNER_ID, 99L)).isFalse();
    assertThat(scoped.isSelectable(OWNER_ID, 99L)).isFalse();

    verify(readService, never()).graph();
    verify(firms, times(1)).findUuidByTenantId(99L);
  }

  @Test
  @DisplayName("scoped(): ohne Projektions-Bean fail-closed, ohne Lesen")
  void scopedMissingReadServiceIsFailClosed() {
    when(readServiceProvider.getIfAvailable()).thenReturn(null);
    final TagVisibilityPolicy scoped = policy.scoped();

    assertThat(scoped.isSelectable(OWNER_ID, FIRM_ID)).isFalse();
    assertThat(scoped.isAssignmentVisible(OWNER_ID, SETTING_FIRM_ID, VIEWER_ID, VIEWER_ID))
        .isFalse();
    assertThat(scoped.isSelectable(TagVisibilityPolicy.GLOBAL_OWNER, FIRM_ID)).isTrue();
    verifyNoInteractions(readService);
  }

  @Test
  @DisplayName("scoped(): ownerFor wie die Regel selbst, scoped() der Regel liefert sie selbst")
  void scopedDelegatesOwnerFor() {
    when(readService.topParents(FIRM_UUID, TODAY)).thenReturn(Set.of(TOP_A, TOP_B));
    when(firms.findTenantIdByUuid(TOP_A)).thenReturn(Optional.of(42L));
    when(firms.findTenantIdByUuid(TOP_B)).thenReturn(Optional.of(7L));
    final TagVisibilityPolicy scoped = policy.scoped();

    assertThat(scoped.ownerFor(FIRM_ID)).contains(7L);
    assertThat(scoped.scoped()).isSameAs(scoped);
  }

  /** Eigentuemer ist oberste Mutter von FIRM und VIEWER; FOREIGN steht ausserhalb. */
  private static List<CorporateGroupGraph.Edge> ownerGraph() {
    final LocalDateTime fetchedAt = LocalDateTime.of(2026, 12, 1, 0, 0);
    return List.of(
        new CorporateGroupGraph.Edge(
            EDGE_OWNER_FIRM,
            OWNER_UUID,
            FIRM_UUID,
            true,
            "ACTIVE",
            null,
            null,
            1,
            fetchedAt,
            1L,
            11L),
        new CorporateGroupGraph.Edge(
            EDGE_OWNER_VIEWER,
            OWNER_UUID,
            VIEWER_UUID,
            true,
            "ACTIVE",
            null,
            null,
            1,
            fetchedAt,
            1L,
            12L));
  }
}
