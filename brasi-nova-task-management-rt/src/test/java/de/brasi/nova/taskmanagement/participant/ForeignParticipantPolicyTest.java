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
import java.util.List;
import java.util.Map;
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
 * Unit-Tests fuer {@link ForeignParticipantPolicy} (Intake #153, Thema 5; gemockt, kein
 * DB-Zugriff).
 *
 * <p>Beweist die Aufnahme-Regel: Nutzer einer fremden Firma X nur, wenn der Eigentuemer-Mandant der
 * Aufgabe laut Dienstleister-Projektion GERADE Dienstleister von X ist; der Dienstleister ist jede
 * Firma der Projektion, nicht fest Firma 1. Gleicher Mandant bleibt ohne jede Abfrage zulaessig.
 * Fehlt die Projektion oder eine Firma, wird fail-closed abgelehnt.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ForeignParticipantPolicyTest {

  private static final long BRASI_ID = 1L;
  private static final long OTHER_PROVIDER_ID = 77L;
  private static final long SERVED_ID = 20L;
  private static final long NOT_SERVED_ID = 30L;
  private static final long UNKNOWN_ID = 99L;
  private static final UUID BRASI_UUID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID OTHER_PROVIDER_UUID =
      UUID.fromString("00000000-0000-0000-0000-000000000077");
  private static final UUID SERVED_UUID = UUID.fromString("00000000-0000-0000-0000-000000000020");
  private static final UUID NOT_SERVED_UUID =
      UUID.fromString("00000000-0000-0000-0000-000000000030");

  @Mock private FirmRelationReadService readService;
  @Mock private FirmReadRepository firms;
  @Mock private ObjectProvider<FirmRelationReadService> readServiceProvider;

  private ForeignParticipantPolicy policy;

  @BeforeEach
  void setUp() {
    when(readServiceProvider.getIfAvailable()).thenReturn(readService);
    when(firms.findUuidByTenantId(BRASI_ID)).thenReturn(Optional.of(BRASI_UUID));
    when(firms.findUuidByTenantId(OTHER_PROVIDER_ID)).thenReturn(Optional.of(OTHER_PROVIDER_UUID));
    when(firms.findUuidByTenantId(SERVED_ID)).thenReturn(Optional.of(SERVED_UUID));
    when(firms.findUuidByTenantId(NOT_SERVED_ID)).thenReturn(Optional.of(NOT_SERVED_UUID));
    when(firms.findUuidByTenantId(UNKNOWN_ID)).thenReturn(Optional.empty());
    policy =
        new ForeignParticipantPolicy(
            List.of(new ProviderAdmissionRule(readServiceProvider, firms)));
  }

  @Test
  @DisplayName("Regression gleicher Mandant: Aufnahme zulaessig ohne jede Abfrage")
  void sameTenantIsAdmittedWithoutLookup() {
    assertThat(policy.mayAdmit(SERVED_ID, SERVED_ID)).isTrue();
    verifyNoInteractions(readService, firms, readServiceProvider);
  }

  @Test
  @DisplayName("Dienstleister nimmt Nutzer einer betreuten Firma auf")
  void providerAdmitsServedFirm() {
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(true);

    assertThat(policy.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(policy.currentReason(BRASI_ID, SERVED_ID)).contains(AdmissionReason.PROVIDER);
  }

  @Test
  @DisplayName("Nutzer einer nicht betreuten Firma wird abgelehnt")
  void providerRejectsNotServedFirm() {
    when(readService.isCurrentProvider(BRASI_UUID, NOT_SERVED_UUID)).thenReturn(false);

    assertThat(policy.mayAdmit(BRASI_ID, NOT_SERVED_ID)).isFalse();
  }

  @Test
  @DisplayName("Dienstleister ist eine andere Firma als Firma 1: gleiche Regeln")
  void otherProviderFollowsSameRules() {
    when(readService.isCurrentProvider(OTHER_PROVIDER_UUID, SERVED_UUID)).thenReturn(true);
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(false);
    when(readService.isCurrentProvider(OTHER_PROVIDER_UUID, NOT_SERVED_UUID)).thenReturn(false);

    assertThat(policy.mayAdmit(OTHER_PROVIDER_ID, SERVED_ID)).isTrue();
    assertThat(policy.mayAdmit(BRASI_ID, SERVED_ID))
        .as("Firma 1 ist nicht der Dienstleister von SERVED und darf deshalb nicht aufnehmen")
        .isFalse();
    assertThat(policy.mayAdmit(OTHER_PROVIDER_ID, NOT_SERVED_ID)).isFalse();
  }

  @Test
  @DisplayName("Nach Ende der Beziehung: keine Aufnahme mehr, Beziehung nicht mehr aktuell")
  void endedRelationRejects() {
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(false);

    assertThat(policy.mayAdmit(BRASI_ID, SERVED_ID)).isFalse();
    assertThat(policy.currentReason(BRASI_ID, SERVED_ID)).isEmpty();
  }

  @Test
  @DisplayName("Fehlt die Projektion: fremde Firma fail-closed abgelehnt")
  void missingProjectionRejects() {
    when(readServiceProvider.getIfAvailable()).thenReturn(null);

    assertThat(policy.mayAdmit(BRASI_ID, SERVED_ID)).isFalse();
    assertThat(policy.currentReason(BRASI_ID, SERVED_ID)).isEmpty();
  }

  @Test
  @DisplayName("Unbekannte Firma (keine UUID): fail-closed abgelehnt")
  void unknownFirmRejects() {
    assertThat(policy.mayAdmit(BRASI_ID, UNKNOWN_ID)).isFalse();
    assertThat(policy.mayAdmit(UNKNOWN_ID, SERVED_ID)).isFalse();
    verifyNoInteractions(readService);
  }

  @Test
  @DisplayName("Weitere Regel (z. B. spaeter Verbund) kommt ohne Umbau der Policy dazu")
  void additionalRuleIsConsultedWithoutRebuild() {
    when(readService.isCurrentProvider(BRASI_UUID, NOT_SERVED_UUID)).thenReturn(false);
    final ForeignAdmissionRule extra =
        new ForeignAdmissionRule() {
          @Override
          public AdmissionReason reason() {
            return AdmissionReason.PROVIDER;
          }

          @Override
          public boolean admits(final long ownerTenantId, final long firmTenantId) {
            return ownerTenantId == BRASI_ID && firmTenantId == NOT_SERVED_ID;
          }

          @Override
          public Set<UUID> admittedFirmRefs(final long ownerTenantId) {
            return ownerTenantId == BRASI_ID ? Set.of(NOT_SERVED_UUID) : Set.of();
          }
        };
    final ForeignParticipantPolicy extended =
        new ForeignParticipantPolicy(
            List.of(new ProviderAdmissionRule(readServiceProvider, firms), extra));

    assertThat(extended.mayAdmit(BRASI_ID, NOT_SERVED_ID)).isTrue();
    assertThat(extended.currentReason(BRASI_ID, NOT_SERVED_ID)).contains(AdmissionReason.PROVIDER);
    assertThat(extended.mayAdmit(OTHER_PROVIDER_ID, NOT_SERVED_ID)).isFalse();
  }

  @Test
  @DisplayName("Ohne Regeln: nur mandantengleiche Aufnahme, fremde Firma fail-closed abgelehnt")
  void noRulesRejectsForeign() {
    final ForeignParticipantPolicy empty = new ForeignParticipantPolicy(List.of());

    assertThat(empty.mayAdmit(SERVED_ID, SERVED_ID)).isTrue();
    assertThat(empty.mayAdmit(BRASI_ID, SERVED_ID)).isFalse();
    assertThat(empty.currentReason(BRASI_ID, SERVED_ID)).isEmpty();
  }

  // ---- Thema tm-group-participants: Dienstleister- und Konzernregel zusammen ---------------

  private static final LocalDate GROUP_DAY = LocalDate.of(2026, 12, 6);
  private static final Clock GROUP_CLOCK =
      Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneId.of("Europe/Berlin"));

  /** Policy wie in Spring: Dienstleister ({@code @Order(10)}) vor Konzern ({@code @Order(20)}). */
  private ForeignParticipantPolicy providerAndGroupPolicy() {
    return new ForeignParticipantPolicy(
        List.of(
            new ProviderAdmissionRule(readServiceProvider, firms),
            new GroupAdmissionRule(readServiceProvider, firms, GROUP_CLOCK)));
  }

  /** Konzern-Projektion: nur BRASI und SERVED teilen (je nach {@code shared}) eine Mutter. */
  private void stubGroup(final boolean shared) {
    when(readService.shareTopParent(any(UUID.class), any(UUID.class), eq(GROUP_DAY)))
        .thenReturn(false);
    when(readService.shareTopParent(BRASI_UUID, SERVED_UUID, GROUP_DAY)).thenReturn(shared);
  }

  @Test
  @DisplayName("Dienstleister und Konzern zugleich: Grund PROVIDER (erste Regel)")
  void providerAndGroupYieldsProvider() {
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(true);
    stubGroup(true);
    final ForeignParticipantPolicy both = providerAndGroupPolicy();

    assertThat(both.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(both.currentReason(BRASI_ID, SERVED_ID)).contains(AdmissionReason.PROVIDER);
  }

  @Test
  @DisplayName("Nur gemeinsamer Konzern: zugelassen mit Grund GROUP")
  void groupOnlyYieldsGroup() {
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(false);
    when(readService.isCurrentProvider(BRASI_UUID, NOT_SERVED_UUID)).thenReturn(false);
    stubGroup(true);
    final ForeignParticipantPolicy both = providerAndGroupPolicy();

    assertThat(both.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(both.currentReason(BRASI_ID, SERVED_ID)).contains(AdmissionReason.GROUP);
    assertThat(both.mayAdmit(BRASI_ID, NOT_SERVED_ID))
        .as("weder Konzern noch Dienstleister")
        .isFalse();
  }

  @Test
  @DisplayName("Endet ein Grund, genuegt der andere (Konzern beendet und umgekehrt)")
  void oneEndedReasonKeepsAdmissionThroughTheOther() {
    final ForeignParticipantPolicy both = providerAndGroupPolicy();

    // Konzern beendet, Dienstleister laeuft weiter.
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(true);
    stubGroup(false);
    assertThat(both.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(both.currentReason(BRASI_ID, SERVED_ID)).contains(AdmissionReason.PROVIDER);

    // Dienstleister beendet, Konzern besteht weiter.
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(false);
    stubGroup(true);
    assertThat(both.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(both.currentReason(BRASI_ID, SERVED_ID)).contains(AdmissionReason.GROUP);
  }

  // ---- Thema tm-foreign-participant-picker: zulaessige Firmen aufzaehlen ---------------------

  /** Konzern-Projektion als echter Graph: {@code parent} ist Mutter von {@code child}. */
  private void stubGraph(final UUID parent, final UUID child) {
    final List<CorporateGroupGraph.Edge> edges =
        parent == null
            ? List.of()
            : List.of(
                new CorporateGroupGraph.Edge(
                    UUID.fromString("00000153-0000-0000-eeee-0000000000e1"),
                    parent,
                    child,
                    true,
                    "ACTIVE",
                    null,
                    null,
                    1,
                    null,
                    1L,
                    null));
    when(readService.graph()).thenReturn(CorporateGroupGraph.of(edges));
  }

  @Test
  @DisplayName("Aufzaehlung: nur Dienstleister liefert PROVIDER")
  void admittedFirmsProviderOnly() {
    when(readService.currentlyServedFirms(BRASI_UUID)).thenReturn(Set.of(SERVED_UUID));
    stubGraph(null, null);

    assertThat(providerAndGroupPolicy().admittedFirms(BRASI_ID))
        .containsExactly(Map.entry(SERVED_UUID, Set.of(AdmissionReason.PROVIDER)));
  }

  @Test
  @DisplayName("Aufzaehlung: nur Konzern liefert GROUP")
  void admittedFirmsGroupOnly() {
    when(readService.currentlyServedFirms(BRASI_UUID)).thenReturn(Set.of());
    stubGraph(BRASI_UUID, NOT_SERVED_UUID);

    assertThat(providerAndGroupPolicy().admittedFirms(BRASI_ID))
        .containsExactly(Map.entry(NOT_SERVED_UUID, Set.of(AdmissionReason.GROUP)));
  }

  @Test
  @DisplayName("Aufzaehlung: Dienstleister und Konzern zugleich liefert beide Gruende")
  void admittedFirmsBothReasons() {
    when(readService.currentlyServedFirms(BRASI_UUID)).thenReturn(Set.of(SERVED_UUID));
    stubGraph(BRASI_UUID, SERVED_UUID);

    final Map<UUID, Set<AdmissionReason>> admitted =
        providerAndGroupPolicy().admittedFirms(BRASI_ID);

    assertThat(admitted).containsOnlyKeys(SERVED_UUID);
    assertThat(admitted.get(SERVED_UUID))
        .containsExactly(AdmissionReason.PROVIDER, AdmissionReason.GROUP);
  }

  @Test
  @DisplayName("Aufzaehlung: keine Beziehung, keine Projektion oder unbekannter Mandant: leer")
  void admittedFirmsEmptyWithoutBasis() {
    when(readService.currentlyServedFirms(BRASI_UUID)).thenReturn(Set.of());
    stubGraph(null, null);
    assertThat(providerAndGroupPolicy().admittedFirms(BRASI_ID)).isEmpty();
    assertThat(providerAndGroupPolicy().admittedFirms(UNKNOWN_ID)).isEmpty();
    assertThat(new ForeignParticipantPolicy(List.of()).admittedFirms(BRASI_ID)).isEmpty();

    when(readServiceProvider.getIfAvailable()).thenReturn(null);
    assertThat(providerAndGroupPolicy().admittedFirms(BRASI_ID)).isEmpty();
  }

  @Test
  @DisplayName("Aufzaehlung: der Eigentuemer-Mandant selbst ist nie enthalten")
  void admittedFirmsNeverContainOwner() {
    when(readService.currentlyServedFirms(BRASI_UUID))
        .thenReturn(Set.of(BRASI_UUID, SERVED_UUID));
    stubGraph(NOT_SERVED_UUID, BRASI_UUID);

    final Map<UUID, Set<AdmissionReason>> admitted =
        providerAndGroupPolicy().admittedFirms(BRASI_ID);

    assertThat(admitted)
        .containsOnlyKeys(SERVED_UUID, NOT_SERVED_UUID)
        .doesNotContainKey(BRASI_UUID);
    assertThat(admitted.get(NOT_SERVED_UUID)).containsExactly(AdmissionReason.GROUP);
  }

  @Test
  @DisplayName("Aufzaehlung und Einzelpruefung stimmen ueberein")
  void admittedFirmsMatchMayAdmit() {
    when(readService.currentlyServedFirms(BRASI_UUID)).thenReturn(Set.of(SERVED_UUID));
    when(readService.isCurrentProvider(BRASI_UUID, SERVED_UUID)).thenReturn(true);
    when(readService.isCurrentProvider(BRASI_UUID, NOT_SERVED_UUID)).thenReturn(false);
    stubGroup(false);
    stubGraph(null, null);
    final ForeignParticipantPolicy both = providerAndGroupPolicy();

    assertThat(both.admittedFirms(BRASI_ID).keySet()).containsExactly(SERVED_UUID);
    assertThat(both.mayAdmit(BRASI_ID, SERVED_ID)).isTrue();
    assertThat(both.mayAdmit(BRASI_ID, NOT_SERVED_ID)).isFalse();
  }
}
