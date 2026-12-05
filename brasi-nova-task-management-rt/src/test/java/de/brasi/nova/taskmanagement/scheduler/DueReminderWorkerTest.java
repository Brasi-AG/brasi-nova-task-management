package de.brasi.nova.taskmanagement.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.notification.ForeignRecipients;
import de.brasi.nova.taskmanagement.notification.NotificationMuteFilter;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.repository.TaskKeysetQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.time.AuditTimeConverter;
import io.keel.framework.api.cache.IdMappingService;
import io.keel.framework.api.exception.BusinessRuleException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Unit-Tests fuer {@link DueReminderWorker}: Frueh-Abbruch per Laufzeit-Flag, Idempotenz bei
 * UNIQUE-Konflikt und Bean-Gating ueber {@code task.scheduler.worker-enabled}.
 */
class DueReminderWorkerTest {

  private static final long TENANT_ID = 560L;
  private static final long TASK_ID = 100L;
  private static final UUID RECIPIENT = UUID.randomUUID();
  private static final UUID TENANT_UUID = UUID.randomUUID();

  private final TaskKeysetQueryRepository taskQueryRepository =
      mock(TaskKeysetQueryRepository.class);
  private final TaskParticipantQueryRepository participantRepository =
      mock(TaskParticipantQueryRepository.class);
  private final DueReminderEmitter emitter = mock(DueReminderEmitter.class);
  private final DictionaryCodeResolver resolver = mock(DictionaryCodeResolver.class);
  private final IdMappingService idMappingService = mock(IdMappingService.class);
  private final AuditTimeConverter auditTimeConverter = mock(AuditTimeConverter.class);
  private final TaskUserStateQueryRepository userStateRepository =
      mock(TaskUserStateQueryRepository.class);

  private DueReminderWorker worker(final boolean enabled) {
    return new DueReminderWorker(
        enabled,
        taskQueryRepository,
        participantRepository,
        emitter,
        resolver,
        idMappingService,
        auditTimeConverter,
        new NotificationMuteFilter(userStateRepository),
        foreignRecipientReader);
  }

  // ---- gates_stoppen_frueh --------------------------------------------------------------------

  @Test
  @DisplayName("gates_stoppen_frueh: enabled=false -> keine Kandidatensuche, kein emit")
  void gates_stoppen_frueh() {
    worker(false).checkDueTasks();

    verify(taskQueryRepository, never()).findDueOpenTasks(any(), any());
    verify(emitter, never()).emitOnce(anyLong(), any(), any(), any(), any(), anyBoolean());
  }

  // ---- uniqueKonflikt_ist_erledigt ------------------------------------------------------------

  @Test
  @DisplayName(
      "uniqueKonflikt_ist_erledigt: DuplicateKeyException aus emitOnce wird als erledigt verschluckt")
  void uniqueKonflikt_ist_erledigt() {
    final Task task = mock(Task.class);
    when(task.getId()).thenReturn(TASK_ID);
    when(task.getTenantId()).thenReturn(TENANT_ID);
    when(task.getTitle()).thenReturn("Faellige Aufgabe");
    final TaskParticipant assignee = mock(TaskParticipant.class);
    when(assignee.getParticipantRef()).thenReturn(RECIPIENT);

    when(auditTimeConverter.zone()).thenReturn(ZoneId.of("Europe/Berlin"));
    when(resolver.resolveTaskStatusOpen()).thenReturn(1L);
    when(taskQueryRepository.findDueOpenTasks(any(LocalDate.class), eq(1L)))
        .thenReturn(List.of(task));
    when(idMappingService.resolveIdToUuid(eq(TENANT_ID), eq(Firm.class), isNull()))
        .thenReturn(TENANT_UUID.toString());
    when(participantRepository.findActiveAssigneesByTaskId(TASK_ID)).thenReturn(List.of(assignee));
    org.mockito.Mockito.doThrow(new BusinessRuleException("UNIQUE-Konflikt"))
        .when(emitter)
        .emitOnce(
            eq(TENANT_ID), eq(TASK_ID), eq(RECIPIENT), any(LocalDate.class), any(), anyBoolean());

    // Der Konflikt darf NICHT nach aussen propagieren (idempotent "bereits erledigt").
    assertThatCode(() -> worker(true).checkDueTasks()).doesNotThrowAnyException();
    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID), eq(TASK_ID), eq(RECIPIENT), any(LocalDate.class), any(), anyBoolean());
  }

  // ---- Intake #158: stummgeschaltete Assignees ------------------------------------------------

  @Test
  @DisplayName(
      "mute_due: stummer Assignee -> emitOnce mit Unterdrueckung, lauter Assignee ohne;"
          + " Mute-Lesung gebuendelt (1 Query je Aufgabe)")
  void stummer_assignee_erhaelt_keine_due_benachrichtigung() {
    final UUID mutedRef = UUID.randomUUID();
    final Task task = mock(Task.class);
    when(task.getId()).thenReturn(TASK_ID);
    when(task.getTenantId()).thenReturn(TENANT_ID);
    when(task.getTitle()).thenReturn("Faellige Aufgabe");
    final TaskParticipant loud = mock(TaskParticipant.class);
    when(loud.getParticipantRef()).thenReturn(RECIPIENT);
    final TaskParticipant muted = mock(TaskParticipant.class);
    when(muted.getParticipantRef()).thenReturn(mutedRef);
    final TaskUserState mutedState = new TaskUserState();
    mutedState.setTaskId(TASK_ID);
    mutedState.setUserRef(mutedRef);
    mutedState.setMuted(true);

    when(auditTimeConverter.zone()).thenReturn(ZoneId.of("Europe/Berlin"));
    when(resolver.resolveTaskStatusOpen()).thenReturn(1L);
    when(taskQueryRepository.findDueOpenTasks(any(LocalDate.class), eq(1L)))
        .thenReturn(List.of(task));
    when(idMappingService.resolveIdToUuid(eq(TENANT_ID), eq(Firm.class), isNull()))
        .thenReturn(TENANT_UUID.toString());
    when(participantRepository.findActiveAssigneesByTaskId(TASK_ID))
        .thenReturn(List.of(loud, muted));
    when(userStateRepository.findMutedByTaskId(eq(TASK_ID))).thenReturn(List.of(mutedState));

    worker(true).checkDueTasks();

    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID), eq(TASK_ID), eq(RECIPIENT), any(LocalDate.class), any(), eq(false));
    verify(emitter, times(1))
        .emitOnce(eq(TENANT_ID), eq(TASK_ID), eq(mutedRef), any(LocalDate.class), any(), eq(true));
    verify(userStateRepository, times(1)).findMutedByTaskId(eq(TASK_ID));
  }

  // ---- Intake #153, Thema 5 Teil 2: DUE an fremde Assignees in ihrer Firma X ------------------

  private static final long FIRM_X = 888L;
  private static final UUID X_ASSIGNEE_A = UUID.fromString("00000059-0000-0059-0000-0000000005e1");
  private static final UUID X_ASSIGNEE_B = UUID.fromString("00000059-0000-0059-0000-0000000005e2");

  @Test
  @DisplayName(
      "#153 DUE an fremde Assignees: je Empfaenger in Firma X, der stumme ohne Benachrichtigung")
  void i153_foreign_assignees_get_due_in_firm_x_and_muted_one_is_suppressed() {
    stubDueTask();
    when(foreignRecipientReader.assigneeRecipients(TASK_ID, TENANT_ID))
        .thenReturn(
            new ForeignRecipients(
                Map.of(FIRM_X, List.of(X_ASSIGNEE_A, X_ASSIGNEE_B)),
                Map.of(FIRM_X, Set.of(X_ASSIGNEE_B))));

    worker(true).checkDueTasks();

    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID),
            eq(TASK_ID),
            eq(X_ASSIGNEE_A),
            eq(FIRM_X),
            any(LocalDate.class),
            any(),
            eq(false));
    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID),
            eq(TASK_ID),
            eq(X_ASSIGNEE_B),
            eq(FIRM_X),
            any(LocalDate.class),
            any(),
            eq(true));
    verify(emitter, times(2))
        .emitOnce(anyLong(), any(), any(), anyLong(), any(), any(), anyBoolean());
    // Keine eigenen Assignees: der Sechs-Argument-Aufruf des Mandanten D bleibt aus.
    verify(emitter, never()).emitOnce(anyLong(), any(), any(), any(), any(), anyBoolean());
  }

  @Test
  @DisplayName(
      "#153 DUE: UNIQUE-Konflikt bei einem fremden Empfaenger wird verschluckt, der naechste"
          + " wird bedient")
  void i153_unique_conflict_at_foreign_recipient_is_swallowed_and_next_is_served() {
    stubDueTask();
    when(foreignRecipientReader.assigneeRecipients(TASK_ID, TENANT_ID))
        .thenReturn(
            new ForeignRecipients(
                Map.of(FIRM_X, List.of(X_ASSIGNEE_A, X_ASSIGNEE_B)), Map.of()));
    org.mockito.Mockito.doThrow(new BusinessRuleException("UNIQUE-Konflikt"))
        .when(emitter)
        .emitOnce(
            eq(TENANT_ID),
            eq(TASK_ID),
            eq(X_ASSIGNEE_A),
            eq(FIRM_X),
            any(LocalDate.class),
            any(),
            anyBoolean());

    assertThatCode(() -> worker(true).checkDueTasks()).doesNotThrowAnyException();

    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID),
            eq(TASK_ID),
            eq(X_ASSIGNEE_A),
            eq(FIRM_X),
            any(LocalDate.class),
            any(),
            eq(false));
    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID),
            eq(TASK_ID),
            eq(X_ASSIGNEE_B),
            eq(FIRM_X),
            any(LocalDate.class),
            any(),
            eq(false));
  }

  @Test
  @DisplayName("#153 DUE ohne fremde Empfaenger: kein Sieben-Argument-Aufruf, eigene wie bisher")
  void i153_no_foreign_recipients_means_no_foreign_emit() {
    stubDueTask();
    final TaskParticipant assignee = mock(TaskParticipant.class);
    when(assignee.getParticipantRef()).thenReturn(RECIPIENT);
    when(participantRepository.findActiveAssigneesByTaskId(TASK_ID)).thenReturn(List.of(assignee));

    worker(true).checkDueTasks();

    verify(foreignRecipientReader).assigneeRecipients(TASK_ID, TENANT_ID);
    verify(emitter, times(1))
        .emitOnce(
            eq(TENANT_ID), eq(TASK_ID), eq(RECIPIENT), any(LocalDate.class), any(), eq(false));
    verify(emitter, never())
        .emitOnce(anyLong(), any(), any(), anyLong(), any(), any(), anyBoolean());
  }

  /** Stellt eine faellige OPEN-Aufgabe im Mandanten D bereit (Titel, Uhr, Status, Firma-UUID). */
  private Task stubDueTask() {
    final Task task = mock(Task.class);
    when(task.getId()).thenReturn(TASK_ID);
    when(task.getTenantId()).thenReturn(TENANT_ID);
    when(task.getTitle()).thenReturn("Faellige Aufgabe");
    when(auditTimeConverter.zone()).thenReturn(ZoneId.of("Europe/Berlin"));
    when(resolver.resolveTaskStatusOpen()).thenReturn(1L);
    when(taskQueryRepository.findDueOpenTasks(any(LocalDate.class), eq(1L)))
        .thenReturn(List.of(task));
    when(idMappingService.resolveIdToUuid(eq(TENANT_ID), eq(Firm.class), isNull()))
        .thenReturn(TENANT_UUID.toString());
    return task;
  }

  // ---- Bean-Gating (beide Flag-Zustaende) -----------------------------------------------------

  @Test
  @DisplayName("worker_bean_present_when_worker_enabled_true")
  void worker_bean_present_when_worker_enabled_true() {
    contextRunner()
        .withPropertyValues("task.scheduler.worker-enabled=true")
        .run(ctx -> assertThat(ctx).hasSingleBean(DueReminderWorker.class));
  }

  @Test
  @DisplayName("worker_bean_absent_when_worker_enabled_false_or_missing")
  void worker_bean_absent_when_worker_enabled_false_or_missing() {
    contextRunner()
        .withPropertyValues("task.scheduler.worker-enabled=false")
        .run(ctx -> assertThat(ctx).doesNotHaveBean(DueReminderWorker.class));
    contextRunner().run(ctx -> assertThat(ctx).doesNotHaveBean(DueReminderWorker.class));
  }

  private ApplicationContextRunner contextRunner() {
    return new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
        .withUserConfiguration(WorkerGatingTestConfig.class);
  }

  /**
   * Stellt die Abhaengigkeiten der Worker-Bean als Mocks bereit + importiert die (bedingte) Bean.
   */
  @Configuration(proxyBeanMethods = false)
  @Import(DueReminderWorker.class)
  static class WorkerGatingTestConfig {

    @Bean
    TaskKeysetQueryRepository taskKeysetQueryRepository() {
      return mock(TaskKeysetQueryRepository.class);
    }

    @Bean
    TaskParticipantQueryRepository taskParticipantQueryRepository() {
      return mock(TaskParticipantQueryRepository.class);
    }

    @Bean
    DueReminderEmitter dueReminderEmitter() {
      return mock(DueReminderEmitter.class);
    }

    @Bean
    DictionaryCodeResolver dictionaryCodeResolver() {
      return mock(DictionaryCodeResolver.class);
    }

    @Bean
    IdMappingService idMappingService() {
      return mock(IdMappingService.class);
    }

    @Bean
    AuditTimeConverter auditTimeConverter() {
      return mock(AuditTimeConverter.class);
    }

    @Bean
    NotificationMuteFilter notificationMuteFilter() {
      return mock(NotificationMuteFilter.class);
    }

    /** Intake #153, Thema 5 Teil 2: Leser fremder Empfaenger; der Worker injiziert ihn. */
    @Bean
    de.brasi.nova.taskmanagement.notification.ForeignRecipientReader foreignRecipientReader() {
      return mock(de.brasi.nova.taskmanagement.notification.ForeignRecipientReader.class);
    }
  }

  // ---- Intake #153, Thema 5 Teil 2: Verdrahtung fremder Empfaenger (B4b) ----

  /** Fremde Empfaenger: standardmaessig keine (leere Lesungen, kein Mute). */
  private final de.brasi.nova.taskmanagement.notification.ForeignRecipientReader
      foreignRecipientReader = emptyForeignRecipientReader();

  private static de.brasi.nova.taskmanagement.notification.ForeignRecipientReader
      emptyForeignRecipientReader() {
    final de.brasi.nova.taskmanagement.notification.ForeignRecipientReader reader =
        org.mockito.Mockito.mock(
            de.brasi.nova.taskmanagement.notification.ForeignRecipientReader.class);
    org.mockito.Mockito.lenient()
        .when(
            reader.memberRecipients(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(de.brasi.nova.taskmanagement.notification.ForeignRecipients.empty());
    org.mockito.Mockito.lenient()
        .when(
            reader.assigneeRecipients(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(de.brasi.nova.taskmanagement.notification.ForeignRecipients.empty());
    return reader;
  }
}
