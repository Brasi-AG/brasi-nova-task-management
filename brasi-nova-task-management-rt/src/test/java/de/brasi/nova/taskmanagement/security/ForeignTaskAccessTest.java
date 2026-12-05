package de.brasi.nova.taskmanagement.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import de.brasi.nova.taskmanagement.participant.ForeignParticipation;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationStatus;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Tests fuer {@link ForeignTaskAccess} (Intake #153, Thema 5): {@code call}/{@code run} binden
 * den Mandanten der Aufgabe (D) und setzen das Fremd-Kennzeichen; danach sind Kontext (X) und
 * Kennzeichen wiederhergestellt, auch bei einer Exception.
 */
class ForeignTaskAccessTest {

  private static final long CONTEXT_TENANT_ID = 700L;
  private static final UUID CONTEXT_TENANT_UUID =
      UUID.fromString("00000000-0000-0000-0000-000000000700");
  private static final long TASK_TENANT_ID = 800L;
  private static final UUID TASK_TENANT_UUID =
      UUID.fromString("00000000-0000-0000-0000-000000000800");

  private ForeignTaskAccess access;

  @BeforeEach
  void setUp() {
    TenantContextHolder.setTenant(new TenantInfo(CONTEXT_TENANT_UUID, CONTEXT_TENANT_ID));
    final Task task = new Task();
    task.setId(11L);
    task.setUuid(UUID.randomUUID());
    task.setTenantId(TASK_TENANT_ID);
    task.setEntityState(EntityState.ACTIVE);
    access =
        new ForeignTaskAccess(
            task,
            new TenantInfo(TASK_TENANT_UUID, TASK_TENANT_ID),
            new ForeignParticipation(
                ForeignParticipationStatus.ACTIVE,
                CONTEXT_TENANT_ID,
                AdmissionReason.PROVIDER,
                false));
  }

  @AfterEach
  void tearDown() {
    TenantContextHolder.clear();
  }

  @Test
  @DisplayName("call: Rumpf laeuft unter Mandant D mit Fremd-Kennzeichen, danach wiederhergestellt")
  void call_bindet_task_mandant_und_kennzeichen() {
    final AtomicReference<Boolean> flagInside = new AtomicReference<>();

    final Long tenantInside =
        access.call(
            () -> {
              flagInside.set(ForeignTaskAccess.foreignScopeActive());
              return TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
            });

    assertThat(tenantInside).isEqualTo(TASK_TENANT_ID);
    assertThat(flagInside.get()).isTrue();
    assertThat(ForeignTaskAccess.foreignScopeActive()).isFalse();
    assertThat(TenantContextHolder.getTenant().map(TenantInfo::id)).contains(CONTEXT_TENANT_ID);
  }

  @Test
  @DisplayName("run: Rumpf laeuft unter Mandant D mit Fremd-Kennzeichen, danach wiederhergestellt")
  void run_bindet_task_mandant_und_kennzeichen() {
    final AtomicReference<Long> tenantInside = new AtomicReference<>();
    final AtomicReference<Boolean> flagInside = new AtomicReference<>();

    access.run(
        () -> {
          tenantInside.set(TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null));
          flagInside.set(ForeignTaskAccess.foreignScopeActive());
        });

    assertThat(tenantInside.get()).isEqualTo(TASK_TENANT_ID);
    assertThat(flagInside.get()).isTrue();
    assertThat(ForeignTaskAccess.foreignScopeActive()).isFalse();
    assertThat(TenantContextHolder.getTenant().map(TenantInfo::id)).contains(CONTEXT_TENANT_ID);
  }

  @Test
  @DisplayName("call mit Exception: Kontext X und Kennzeichen werden trotzdem wiederhergestellt")
  void call_stellt_bei_exception_wieder_her() {
    assertThatThrownBy(
            () ->
                access.call(
                    () -> {
                      throw new IllegalStateException("Fehler im Rumpf");
                    }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(ForeignTaskAccess.foreignScopeActive()).isFalse();
    assertThat(TenantContextHolder.getTenant().map(TenantInfo::id)).contains(CONTEXT_TENANT_ID);
  }

  @Test
  @DisplayName("run mit Exception: Kontext X und Kennzeichen werden trotzdem wiederhergestellt")
  void run_stellt_bei_exception_wieder_her() {
    assertThatThrownBy(
            () ->
                access.run(
                    () -> {
                      throw new IllegalStateException("Fehler im Rumpf");
                    }))
        .isInstanceOf(IllegalStateException.class);

    assertThat(ForeignTaskAccess.foreignScopeActive()).isFalse();
    assertThat(TenantContextHolder.getTenant().map(TenantInfo::id)).contains(CONTEXT_TENANT_ID);
  }

  @Test
  @DisplayName("verschachtelt: inneres call stellt das aeussere Kennzeichen wieder her")
  void verschachteltes_call_behaelt_aeusseres_kennzeichen() {
    final AtomicReference<Boolean> flagAfterInner = new AtomicReference<>();

    access.run(
        () -> {
          access.run(() -> {});
          flagAfterInner.set(ForeignTaskAccess.foreignScopeActive());
        });

    assertThat(flagAfterInner.get()).isTrue();
    assertThat(ForeignTaskAccess.foreignScopeActive()).isFalse();
  }

  @Test
  @DisplayName("taskTenantId und ended spiegeln Aufgabe und Beteiligung")
  void task_tenant_id_und_ended() {
    assertThat(access.taskTenantId()).isEqualTo(TASK_TENANT_ID);
    assertThat(access.ended()).isFalse();

    final ForeignTaskAccess ended =
        new ForeignTaskAccess(
            access.task(),
            access.taskTenant(),
            new ForeignParticipation(
                ForeignParticipationStatus.ENDED, CONTEXT_TENANT_ID, null, false));
    assertThat(ended.ended()).isTrue();
  }
}
