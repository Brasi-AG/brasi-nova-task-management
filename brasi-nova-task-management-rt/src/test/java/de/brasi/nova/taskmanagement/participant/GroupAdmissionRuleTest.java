package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.firmrelation.CorporateGroupGraph;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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
 * Unit-Tests fuer {@link GroupAdmissionRule} (Thema {@code tm-group-participants}; gemockt, kein
 * DB-Zugriff).
 *
 * <p>Die Projektion beantwortet {@code shareTopParent} hier mit einem echten {@link
 * CorporateGroupGraph} aus festen Kanten, nur fuer den Stichtag der Testuhr. Beweist: Schwester und
 * Enkelin (transitiv) zugelassen; eine Firma mit zwei Konzernmuettern teilt mit beiden Verbuenden,
 * die Verbuende untereinander nicht; ohne Kante, ohne Projektion oder bei unbekannter Firma
 * fail-closed abgelehnt.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GroupAdmissionRuleTest {

  private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZONE);
  private static final LocalDate DAY = LocalDate.of(2026, 12, 6);

  /** Konzern M: Toechter D (Eigentuemer) und X (Schwester), Tochter K mit Enkelin E. */
  private static final long M = 100L;

  private static final long D = 101L;
  private static final long X = 102L;
  private static final long K = 103L;
  private static final long E = 104L;

  /** Zwei Konzernmuetter A und B: C gehoert beiden, TA nur A, TB nur B. */
  private static final long A = 200L;

  private static final long B = 201L;
  private static final long C = 202L;
  private static final long TA = 203L;
  private static final long TB = 204L;

  /** Firma ohne Konzernkante (etwa nur Beteiligung oder Kammer, in application gefiltert). */
  private static final long N = 300L;

  /** Firma ohne UUID im Firmenstamm. */
  private static final long UNKNOWN = 999L;

  private static final AtomicLong ROW_IDS = new AtomicLong();

  @Mock private FirmRelationReadService readService;
  @Mock private FirmReadRepository firms;
  @Mock private ObjectProvider<FirmRelationReadService> readServiceProvider;

  private GroupAdmissionRule rule;

  @BeforeEach
  void setUp() {
    when(readServiceProvider.getIfAvailable()).thenReturn(readService);
    for (final long id : List.of(M, D, X, K, E, A, B, C, TA, TB, N)) {
      when(firms.findUuidByTenantId(id)).thenReturn(Optional.of(uuid(id)));
    }
    when(firms.findUuidByTenantId(UNKNOWN)).thenReturn(Optional.empty());

    final List<CorporateGroupGraph.Edge> edges = new ArrayList<>();
    edges.add(edge(M, D));
    edges.add(edge(M, X));
    edges.add(edge(M, K));
    edges.add(edge(K, E));
    edges.add(edge(A, C));
    edges.add(edge(B, C));
    edges.add(edge(A, TA));
    edges.add(edge(B, TB));
    final CorporateGroupGraph graph = CorporateGroupGraph.of(edges);
    // Nur der Stichtag der Testuhr ist gestubbt: ein anderer Tag liefert false.
    when(readService.shareTopParent(any(UUID.class), any(UUID.class), eq(DAY)))
        .thenAnswer(
            inv -> graph.shareTopParent(inv.getArgument(0), inv.getArgument(1), DAY));

    rule = new GroupAdmissionRule(readServiceProvider, firms, CLOCK);
  }

  @Test
  @DisplayName("Grund der Regel ist GROUP")
  void reasonIsGroup() {
    assertThat(rule.reason()).isEqualTo(AdmissionReason.GROUP);
  }

  @Test
  @DisplayName("Konzernschwester wird zugelassen")
  void sisterIsAdmitted() {
    assertThat(rule.admits(D, X)).isTrue();
    assertThat(rule.admits(X, D)).isTrue();
  }

  @Test
  @DisplayName("Enkelin derselben obersten Mutter wird zugelassen (transitiv)")
  void grandchildIsAdmitted() {
    assertThat(rule.admits(D, E)).isTrue();
    assertThat(rule.admits(E, D)).isTrue();
  }

  @Test
  @DisplayName("Zwei Konzernmuetter: C mit beiden Verbuenden, Tochter A nicht mit Tochter B")
  void firmWithTwoMothersSharesWithBothGroupsButGroupsStaySeparate() {
    assertThat(rule.admits(TA, C)).as("A-Verbund nimmt C auf").isTrue();
    assertThat(rule.admits(TB, C)).as("B-Verbund nimmt C auf").isTrue();
    assertThat(rule.admits(C, TA)).isTrue();
    assertThat(rule.admits(C, TB)).isTrue();
    assertThat(rule.admits(TA, TB)).as("Tochter A laesst Tochter B nicht zu").isFalse();
    assertThat(rule.admits(TB, TA)).isFalse();
  }

  @Test
  @DisplayName("Firma ohne Konzernkante wird abgelehnt")
  void firmWithoutEdgeIsRejected() {
    assertThat(rule.admits(D, N)).isFalse();
    assertThat(rule.admits(N, D)).isFalse();
    assertThat(rule.admits(D, TA)).as("anderer Konzern").isFalse();
  }

  @Test
  @DisplayName("Fehlt die Projektion: fail-closed abgelehnt")
  void missingProjectionRejects() {
    when(readServiceProvider.getIfAvailable()).thenReturn(null);

    assertThat(rule.admits(D, X)).isFalse();
  }

  @Test
  @DisplayName("Unbekannte Firma (keine UUID): fail-closed abgelehnt, keine Projektionsabfrage")
  void unknownFirmRejects() {
    assertThat(rule.admits(D, UNKNOWN)).isFalse();
    assertThat(rule.admits(UNKNOWN, D)).isFalse();
    verifyNoInteractions(readService);
  }

  private static UUID uuid(final long id) {
    return new UUID(0L, id);
  }

  private static CorporateGroupGraph.Edge edge(final long mother, final long child) {
    final long rowId = ROW_IDS.incrementAndGet();
    return new CorporateGroupGraph.Edge(
        new UUID(1L, rowId),
        uuid(mother),
        uuid(child),
        true,
        "ACTIVE",
        LocalDate.of(2020, 1, 1),
        null,
        1,
        null,
        child,
        rowId);
  }
}
