package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.notification.NotificationService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * Prueft {@link PersonalScope} (Intake #153, Thema 5 Teil 2) mit gemockten Diensten und echtem
 * {@link TenantContextHolder}: persoenliche Schreibungen laufen im Mandanten der Person, der
 * Kontext des Aufrufers (D) ist danach wiederhergestellt, Generation-Bumps folgen der totalen
 * Ordnung (Mandant aufsteigend, darin UUID).
 */
class PersonalScopeTest {

  private static final long D = 100L;
  private static final UUID D_UUID = UUID.fromString("00000153-0000-0005-0000-000000000100");
  private static final long X = 7L;
  private static final UUID X_UUID = UUID.fromString("00000153-0000-0005-0000-000000000007");
  private static final long Y = 300L;
  private static final UUID Y_UUID = UUID.fromString("00000153-0000-0005-0000-000000000300");

  private static final UUID REF_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID REF_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  private static final UUID REF_C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

  private final FirmReadRepository firmReadRepository = mock(FirmReadRepository.class);
  private final InboxGenerationService inboxGenerationService = mock(InboxGenerationService.class);
  private final InboxSignalService inboxSignalService = mock(InboxSignalService.class);
  private final NotificationService notificationService = mock(NotificationService.class);

  private PersonalScope scope;

  @BeforeEach
  void setUp() {
    TenantContextHolder.setTenant(new TenantInfo(D_UUID, D));
    when(firmReadRepository.findUuidByTenantIdAnyStatus(X)).thenReturn(Optional.of(X_UUID));
    when(firmReadRepository.findUuidByTenantIdAnyStatus(Y)).thenReturn(Optional.of(Y_UUID));
    when(firmReadRepository.findUuidByTenantIdAnyStatus(D)).thenReturn(Optional.of(D_UUID));
    scope =
        new PersonalScope(
            firmReadRepository, inboxGenerationService, inboxSignalService, notificationService);
  }

  @AfterEach
  void clearTenant() {
    TenantContextHolder.clear();
  }

  private static Optional<Long> contextTenantId() {
    return TenantContextHolder.getTenant().map(TenantInfo::id);
  }

  @Test
  @DisplayName("inTenantOf: Rumpf laeuft im Mandanten X, danach wieder D")
  void runsUnderPersonTenantAndRestores() {
    final AtomicReference<TenantInfo> seen = new AtomicReference<>();

    final String result =
        scope.inTenantOf(
            X,
            () -> {
              seen.set(TenantContextHolder.getTenant().orElseThrow());
              return "ok";
            });

    assertThat(result).isEqualTo("ok");
    assertThat(seen.get()).isEqualTo(new TenantInfo(X_UUID, X));
    assertThat(contextTenantId()).contains(D);
  }

  @Test
  void inactive_foreign_firm_still_allows_existing_personal_writes() {
    when(firmReadRepository.findUuidByTenantId(X)).thenReturn(Optional.empty());
    final String result = scope.inTenantOf(X, () -> "geschrieben");
    assertThat(result).isEqualTo("geschrieben");
    verify(firmReadRepository).findUuidByTenantIdAnyStatus(X);
    verify(firmReadRepository, never()).findUuidByTenantId(X);
    assertThat(contextTenantId()).contains(D);
  }

  @Test
  @DisplayName("inTenantOf: nach Exception im Rumpf ist der Kontext wieder D")
  void restoresContextAfterException() {
    assertThatThrownBy(
            () ->
                scope.inTenantOf(
                    X,
                    (Runnable)
                        () -> {
                          throw new IllegalArgumentException("Abbruch");
                        }))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Abbruch");

    assertThat(contextTenantId()).contains(D);
  }

  @Test
  @DisplayName("inTenantOf: eigener Kontext-Mandant ohne Wechsel und ohne Firmenlesung")
  void ownTenantRunsDirectly() {
    final AtomicReference<Optional<Long>> seen = new AtomicReference<>();

    scope.inTenantOf(D, () -> seen.set(contextTenantId()));

    assertThat(seen.get()).contains(D);
    assertThat(contextTenantId()).contains(D);
    verifyNoInteractions(firmReadRepository);
  }

  @Test
  @DisplayName("inTenantOf: unbekannte Firma ergibt IllegalStateException, Rumpf laeuft nicht")
  void unknownFirmFails() {
    when(firmReadRepository.findUuidByTenantIdAnyStatus(999L)).thenReturn(Optional.empty());
    final AtomicReference<Boolean> ran = new AtomicReference<>(Boolean.FALSE);

    assertThatThrownBy(() -> scope.inTenantOf(999L, () -> ran.set(Boolean.TRUE)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("999");

    assertThat(ran.get()).isFalse();
    assertThat(contextTenantId()).contains(D);
  }

  @Test
  @DisplayName("bumpAndSignal: Mandant aufsteigend, darin UUID; jeder Bump unter seinem Mandanten")
  void bumpsInTotalOrder() {
    final List<Long> bumpContexts = new ArrayList<>();
    final List<List<UUID>> bumpedRefs = new ArrayList<>();
    doAnswer(
            invocation -> {
              bumpContexts.add(contextTenantId().orElseThrow());
              bumpedRefs.add(new ArrayList<>(invocation.<Collection<UUID>>getArgument(1)));
              return null;
            })
        .when(inboxGenerationService)
        .bumpSorted(anyLong(), anyCollection());
    final Map<Long, List<UUID>> readers = new LinkedHashMap<>();
    readers.put(Y, List.of(REF_C, REF_A));
    readers.put(D, List.of(REF_B, REF_A, REF_B));
    readers.put(X, List.of(REF_C, REF_B));

    scope.bumpAndSignal(readers);

    final InOrder order = inOrder(inboxGenerationService);
    order.verify(inboxGenerationService).bumpSorted(eq(X), anyCollection());
    order.verify(inboxGenerationService).bumpSorted(eq(D), anyCollection());
    order.verify(inboxGenerationService).bumpSorted(eq(Y), anyCollection());
    assertThat(bumpContexts).containsExactly(X, D, Y);
    assertThat(bumpedRefs)
        .containsExactly(List.of(REF_B, REF_C), List.of(REF_A, REF_B), List.of(REF_A, REF_C));
    assertThat(contextTenantId()).contains(D);
    verify(firmReadRepository, never()).findUuidByTenantIdAnyStatus(D);
  }

  @Test
  @DisplayName("bumpAndSignal: Signal je Mandant nach allen Bumps, leere Mengen ohne Wirkung")
  void signalsPerTenant() {
    final Map<Long, List<UUID>> readers = new LinkedHashMap<>();
    readers.put(X, List.of(REF_B, REF_A));
    readers.put(D, List.of(REF_C));
    readers.put(Y, List.of());

    scope.bumpAndSignal(readers);

    final InOrder order = inOrder(inboxGenerationService, inboxSignalService);
    order.verify(inboxGenerationService).bumpSorted(eq(X), anyCollection());
    order.verify(inboxGenerationService).bumpSorted(eq(D), anyCollection());
    order.verify(inboxSignalService).invalidate(eq(X), eq(List.of(REF_A, REF_B)));
    order.verify(inboxSignalService).invalidate(eq(D), eq(List.of(REF_C)));
    verify(inboxGenerationService, never()).bumpSorted(eq(Y), any());
    verify(inboxSignalService, never()).invalidate(eq(Y), any());
    verify(firmReadRepository, never()).findUuidByTenantIdAnyStatus(Y);
  }

  @Test
  @DisplayName("emit: Benachrichtigung entsteht im Mandanten des Empfaengers, danach wieder D")
  void emitRunsUnderRecipientTenant() {
    final UUID notificationId = UUID.randomUUID();
    final UUID actor = UUID.randomUUID();
    final AtomicReference<Optional<Long>> seen = new AtomicReference<>();
    when(notificationService.emit(REF_A, 42L, "ASSIGN", "INFO", "Text", "Titel", actor))
        .thenAnswer(
            invocation -> {
              seen.set(contextTenantId());
              return notificationId;
            });

    final UUID result = scope.emit(X, REF_A, 42L, "ASSIGN", "INFO", "Text", "Titel", actor);

    assertThat(result).isEqualTo(notificationId);
    assertThat(seen.get()).contains(X);
    assertThat(contextTenantId()).contains(D);

    seen.set(Optional.empty());
    scope.emit(new Recipient(D, REF_A), 42L, "ASSIGN", "INFO", "Text", "Titel", actor);

    assertThat(seen.get()).contains(D);
    verify(firmReadRepository, never()).findUuidByTenantIdAnyStatus(D);
  }

  @Test
  @DisplayName("Recipient: Ordnung nach Mandant, darin UUID")
  void recipientOrder() {
    final List<Recipient> sorted =
        new ArrayList<>(
            List.of(new Recipient(Y, REF_A), new Recipient(X, REF_C), new Recipient(X, REF_A)));

    sorted.sort(null);

    assertThat(sorted)
        .containsExactly(new Recipient(X, REF_A), new Recipient(X, REF_C), new Recipient(Y, REF_A));
  }
}
