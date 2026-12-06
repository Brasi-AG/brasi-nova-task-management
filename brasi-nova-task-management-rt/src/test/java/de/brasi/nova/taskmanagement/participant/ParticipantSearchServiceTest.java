package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.paging.KeysetCursor;
import de.brasi.nova.taskmanagement.participant.model.ParticipantPage;
import de.brasi.nova.taskmanagement.participant.model.ParticipantSummary;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.validation.EntityValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Unit-Tests fuer {@link ParticipantSearchService} (gemockt, kein DB-Zugriff).
 *
 * <p>TDD-Rationale:
 *
 * <ol>
 *   <li>hasMore + nextCursor (limit+1-Logik)
 *   <li>limit-Clamp [1, 100]
 *   <li>q blank -> kein LIKE-Filter; q vorhanden -> LIKE-escape
 *   <li>Cursor-Roundtrip (KeysetCursor reuse)
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ParticipantSearchServiceTest {

  private static final long TENANT_ID = 550L;

  /** UUID des eigenen Mandanten D. */
  private static final UUID OWNER_UUID = UUID.fromString("00000000-0000-0000-0000-000000000550");

  /** Eigener Mandant D (Request-Mandant). */
  private static final TenantInfo OWNER = new TenantInfo(OWNER_UUID, TENANT_ID);

  /** Interne ID der fremden Firma X. */
  private static final long FOREIGN_ID = 551L;

  /** UUID der fremden Firma X. */
  private static final UUID FOREIGN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000551");

  /** Meldung bei unzulaessiger oder unbekannter Firma. */
  private static final String NOT_ADMITTED = "Diese Firma kann nicht beteiligt werden.";

  @Mock private UserReadRepository userReadRepository;

  @Mock private FirmReadRepository firmReadRepository;

  @Mock private ForeignParticipantPolicy foreignParticipantPolicy;

  private ParticipantSearchService service;

  @BeforeEach
  void setUp() {
    service =
        new ParticipantSearchService(
            userReadRepository, firmReadRepository, foreignParticipantPolicy);
  }

  // ---- Firmenwahl (Intake #153, tm-foreign-participant-picker) --------------------------------

  @Test
  @DisplayName(
      "eigene_firma_als_firmId_wie_ohne_firmId: kein Firmen-Lookup, Mandant D, firmId=D je Eintrag")
  void eigene_firma_als_firmId_wie_ohne_firmId() {
    final List<Long> tenantsAtRead = new ArrayList<>();
    when(userReadRepository.findFirstPage(isNull(), eq(11)))
        .thenAnswer(
            inv -> {
              tenantsAtRead.add(currentTenantId());
              return buildUsers(2);
            });

    final ParticipantPage own =
        TenantContextHolder.runWithTenant(
            OWNER, () -> service.search(OWNER, OWNER_UUID, null, null, 10));
    final ParticipantPage withoutFirm =
        TenantContextHolder.runWithTenant(OWNER, () -> service.search(OWNER, null, null, null, 10));

    assertThat(tenantsAtRead).containsExactly(TENANT_ID, TENANT_ID);
    assertThat(own.items()).extracting(ParticipantSummary::firmId).containsOnly(OWNER_UUID);
    assertThat(withoutFirm.items()).extracting(ParticipantSummary::firmId).containsOnly(OWNER_UUID);
    verify(firmReadRepository, never()).findTenantIdByUuid(any());
    verify(foreignParticipantPolicy, never()).mayAdmit(anyLong(), anyLong());
  }

  @Test
  @DisplayName(
      "zulaessige_fremde_firma_sucht_unter_ihrem_mandanten: Lesung unter X, firmId=X je Eintrag,"
          + " danach wieder D")
  void zulaessige_fremde_firma_sucht_unter_ihrem_mandanten() {
    when(firmReadRepository.findTenantIdByUuid(FOREIGN_UUID)).thenReturn(Optional.of(FOREIGN_ID));
    when(foreignParticipantPolicy.mayAdmit(TENANT_ID, FOREIGN_ID)).thenReturn(true);
    final AtomicReference<Long> tenantAtRead = new AtomicReference<>();
    when(userReadRepository.findFirstPage(eq("%anna%"), eq(11)))
        .thenAnswer(
            inv -> {
              tenantAtRead.set(currentTenantId());
              return buildUsers(2);
            });

    final AtomicReference<Long> tenantAfter = new AtomicReference<>();
    final ParticipantPage page =
        TenantContextHolder.runWithTenant(
            OWNER,
            () -> {
              final ParticipantPage result = service.search(OWNER, FOREIGN_UUID, "anna", null, 10);
              tenantAfter.set(currentTenantId());
              return result;
            });

    assertThat(tenantAtRead.get()).isEqualTo(FOREIGN_ID);
    assertThat(tenantAfter.get()).isEqualTo(TENANT_ID);
    assertThat(page.items()).hasSize(2);
    assertThat(page.items()).extracting(ParticipantSummary::firmId).containsOnly(FOREIGN_UUID);
  }

  @Test
  @DisplayName("nicht_zulaessige_firma_wird_abgelehnt: mayAdmit=false -> 400, keine Benutzerlesung")
  void nicht_zulaessige_firma_wird_abgelehnt() {
    when(firmReadRepository.findTenantIdByUuid(FOREIGN_UUID)).thenReturn(Optional.of(FOREIGN_ID));
    when(foreignParticipantPolicy.mayAdmit(TENANT_ID, FOREIGN_ID)).thenReturn(false);

    assertThatThrownBy(
            () ->
                TenantContextHolder.runWithTenant(
                    OWNER, () -> service.search(OWNER, FOREIGN_UUID, null, null, 10)))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(NOT_ADMITTED);
    verify(userReadRepository, never()).findFirstPage(any(), anyInt());
    verify(userReadRepository, never()).findPage(any(), any(), anyInt());
  }

  @Test
  @DisplayName("unbekannte_firma_wird_abgelehnt: kein Stammsatz -> 400, keine Regelpruefung")
  void unbekannte_firma_wird_abgelehnt() {
    when(firmReadRepository.findTenantIdByUuid(FOREIGN_UUID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                TenantContextHolder.runWithTenant(
                    OWNER, () -> service.search(OWNER, FOREIGN_UUID, null, null, 10)))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(NOT_ADMITTED);
    verify(foreignParticipantPolicy, never()).mayAdmit(anyLong(), anyLong());
    verify(userReadRepository, never()).findFirstPage(any(), anyInt());
  }

  /** Interne ID des aktuell gesetzten Mandanten, {@code null} ohne Kontext. */
  private static Long currentTenantId() {
    return TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
  }

  // ---- hasMore + nextCursor -------------------------------------------------------------------

  @Test
  @DisplayName(
      "hasMore_und_nextCursor_wenn_mehr_als_limit_eintraege: limit+1 Abfrage -> hasMore=true")
  void hasMore_und_nextCursor_wenn_mehr_als_limit_eintraege() {
    final int limit = 3;
    // Repository liefert limit+1 Eintraege
    final List<User> users = buildUsers(limit + 1);
    when(userReadRepository.findFirstPage(isNull(), eq(limit + 1))).thenReturn(users);

    final ParticipantPage page = service.search(OWNER, null, null, null, limit);

    assertThat(page.hasMore()).isTrue();
    assertThat(page.items()).hasSize(limit);
    assertThat(page.nextCursor()).isNotNull().isNotBlank();
  }

  @Test
  @DisplayName("hasMore_false_wenn_letzte_seite: genau limit Eintraege -> hasMore=false")
  void hasMore_false_wenn_letzte_seite() {
    final int limit = 5;
    final List<User> users = buildUsers(limit);
    when(userReadRepository.findFirstPage(isNull(), eq(limit + 1))).thenReturn(users);

    final ParticipantPage page = service.search(OWNER, null, null, null, limit);

    assertThat(page.hasMore()).isFalse();
    assertThat(page.nextCursor()).isNull();
    assertThat(page.items()).hasSize(limit);
  }

  // ---- limit-Clamp [1, 100] ------------------------------------------------------------------

  @Test
  @DisplayName("limit_clamp_0_wird_zu_1: limit=0 wird auf 1 geclampt")
  void limit_clamp_0_wird_zu_1() {
    when(userReadRepository.findFirstPage(isNull(), eq(2))).thenReturn(List.of());

    service.search(OWNER, null, null, null, 0);

    verify(userReadRepository).findFirstPage(isNull(), eq(2)); // 1+1
  }

  @Test
  @DisplayName("limit_clamp_200_wird_zu_100: limit=200 wird auf 100 geclampt")
  void limit_clamp_200_wird_zu_100() {
    when(userReadRepository.findFirstPage(isNull(), eq(101))).thenReturn(List.of());

    service.search(OWNER, null, null, null, 200);

    verify(userReadRepository).findFirstPage(isNull(), eq(101)); // 100+1
  }

  // ---- q-blank = kein Filter -----------------------------------------------------------------

  @Test
  @DisplayName("q_blank_kein_like_filter: leeres q -> findFirstPage mit like=null")
  void q_blank_kein_like_filter() {
    when(userReadRepository.findFirstPage(isNull(), anyInt())).thenReturn(List.of());

    service.search(OWNER, null, "  ", null, 10);

    verify(userReadRepository).findFirstPage(isNull(), eq(11));
  }

  @Test
  @DisplayName("q_null_kein_like_filter: null q -> findFirstPage mit like=null")
  void q_null_kein_like_filter() {
    when(userReadRepository.findFirstPage(isNull(), anyInt())).thenReturn(List.of());

    service.search(OWNER, null, null, null, 10);

    verify(userReadRepository).findFirstPage(isNull(), eq(11));
  }

  @Test
  @DisplayName("q_vorhanden_like_escaped: q='test' -> LIKE '%test%' mit escape")
  void q_vorhanden_like_escaped() {
    final String q = "test";
    when(userReadRepository.findFirstPage(eq("%test%"), eq(11))).thenReturn(List.of());

    service.search(OWNER, null, q, null, 10);

    verify(userReadRepository).findFirstPage(eq("%test%"), eq(11));
  }

  @Test
  @DisplayName("q_mit_sonderzeichen_escaped: q='50%' -> LIKE '%50[%]%'")
  void q_mit_sonderzeichen_escaped() {
    final String q = "50%";
    when(userReadRepository.findFirstPage(eq("%50[%]%"), eq(11))).thenReturn(List.of());

    service.search(OWNER, null, q, null, 10);

    verify(userReadRepository).findFirstPage(eq("%50[%]%"), eq(11));
  }

  @Test
  @DisplayName("q_mit_unterstrich_escaped: q='a_b' -> LIKE '%a[_]b%'")
  void q_mit_unterstrich_escaped() {
    final String q = "a_b";
    when(userReadRepository.findFirstPage(eq("%a[_]b%"), eq(11))).thenReturn(List.of());

    service.search(OWNER, null, q, null, 10);

    verify(userReadRepository).findFirstPage(eq("%a[_]b%"), eq(11));
  }

  // ---- Cursor-Roundtrip -----------------------------------------------------------------------

  @Test
  @DisplayName("cursor_roundtrip: nextCursor von Seite1 kann fuer Seite2 dekodiert werden")
  void cursor_roundtrip() {
    final int limit = 2;
    final List<User> page1Users = buildUsers(limit + 1); // hasMore=true
    when(userReadRepository.findFirstPage(isNull(), eq(limit + 1))).thenReturn(page1Users);

    final ParticipantPage page1 = service.search(OWNER, null, null, null, limit);
    assertThat(page1.hasMore()).isTrue();
    assertThat(page1.nextCursor()).isNotNull();

    // Cursor dekodieren: muss 1 Token enthalten (die EXTERNALID des letzten Elements)
    final List<String> tokens = KeysetCursor.decode(page1.nextCursor(), 1);
    assertThat(tokens).hasSize(1);
    // Token muss die UUID des letzten Elements (page1.items().last()) sein
    final ParticipantSummary last = page1.items().get(page1.items().size() - 1);
    assertThat(tokens.get(0)).isEqualTo(last.userRef().toString());

    // Seite 2 abrufen: findPage wird aufgerufen
    final UUID afterExternalId = UUID.fromString(tokens.get(0));
    final List<User> page2Users = buildUsers(1); // 1 Eintrag, keine weitere Seite
    when(userReadRepository.findPage(isNull(), eq(afterExternalId), eq(limit + 1)))
        .thenReturn(page2Users);

    final ParticipantPage page2 = service.search(OWNER, null, null, page1.nextCursor(), limit);
    assertThat(page2.hasMore()).isFalse();
    assertThat(page2.items()).hasSize(1);
  }

  // ---- Hilfsmethode ---------------------------------------------------------------------------

  private List<User> buildUsers(final int count) {
    final List<User> users = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      final User u = new User();
      u.setUuid(UUID.randomUUID());
      u.setId(1000002000L + i);
      u.setLoginName("user" + i + "@test.de");
      u.setFullName("Test User " + i);
      u.setTenantId(TENANT_ID);
      users.add(u);
    }
    return users;
  }
}
