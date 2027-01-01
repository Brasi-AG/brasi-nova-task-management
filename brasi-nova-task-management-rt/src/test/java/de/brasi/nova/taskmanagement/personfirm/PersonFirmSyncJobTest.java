package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.security.liveauthz.EffectivePermissions;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PersonFirmSyncJobTest {
  private final PersonFirmClient client = mock(PersonFirmClient.class);
  private final PersonFirmWriter writer = mock(PersonFirmWriter.class);
  private final TaskPersonFirmRepository pairs = mock(TaskPersonFirmRepository.class);
  private final UUID present = UUID.randomUUID();
  private final UUID missing = UUID.randomUUID();
  private PersonFirmSyncJob job;

  @BeforeEach
  void setUp() {
    job = new PersonFirmSyncJob(client, writer, pairs, "Europe/Berlin");
    when(pairs.findActivePersonRefs()).thenReturn(List.of(present, missing));
    when(writer.apply(any(), any(), any())).thenReturn(new PersonFirmWriter.Counts(1, 0, 0));
  }

  @Test
  void complete_bulk_checks_missing_person_and_404_revokes() {
    when(client.fetchPage(0)).thenReturn(List.of(response(present)));
    when(client.fetchPage(1)).thenReturn(List.of());
    when(client.fetchPerson(missing)).thenReturn(Optional.empty());
    job.run();
    verify(writer).apply(eq(present), eq(Set.of()), any());
    verify(writer).apply(eq(missing), eq(Set.of()), any());
  }

  @Test
  void missing_person_200_is_applied_and_error_keeps_pairs() {
    when(client.fetchPage(0)).thenReturn(List.of());
    when(client.fetchPerson(present)).thenReturn(Optional.of(response(present)));
    when(client.fetchPerson(missing)).thenThrow(new PersonFirmFetchException());
    job.run();
    verify(writer).apply(eq(present), eq(Set.of()), any());
    verify(writer, never()).apply(eq(missing), any(), any());
  }

  @Test
  void interrupted_bulk_never_revokes_due_to_absence() {
    when(client.fetchPage(0)).thenReturn(List.of(response(present)));
    when(client.fetchPage(1)).thenThrow(new PersonFirmFetchException());
    job.run();
    verify(writer).apply(eq(present), any(), any());
    verify(client, never()).fetchPerson(any());
    verify(writer, never()).apply(eq(missing), any(), any());
  }

  @Test
  void person_failure_continues_and_logs_only_counts_and_exception_class() {
    final UUID firm = UUID.randomUUID();
    final var sensitiveResponse =
        new EffectivePermissions(
            present,
            1,
            List.of(TaskManagementPermissions.TASK_READ),
            List.of(firm),
            Map.of(firm, List.of("synthetic-module:SYNTHETIC_PERMISSION")));
    when(client.fetchPage(0)).thenReturn(List.of(sensitiveResponse, response(missing)));
    when(client.fetchPage(1)).thenReturn(List.of());
    when(writer.apply(eq(present), any(), any()))
        .thenThrow(new IllegalStateException("synthetic-rights-and-response-body"));
    final Logger logger = (Logger) LoggerFactory.getLogger(PersonFirmSyncJob.class);
    final ListAppender<ILoggingEvent> capture = new ListAppender<>();
    capture.start();
    logger.addAppender(capture);
    try {
      job.run();
      verify(writer).apply(eq(missing), any(), any());
      assertThat(capture.list)
          .allSatisfy(
              event -> {
                assertThat(event.getFormattedMessage())
                    .doesNotContain(
                        "synthetic-rights-and-response-body",
                        present.toString(),
                        firm.toString(),
                        TaskManagementPermissions.TASK_READ,
                        "synthetic-module:SYNTHETIC_PERMISSION");
                assertThat(event.getThrowableProxy()).isNull();
              });
      assertThat(capture.list)
          .anySatisfy(
              event -> assertThat(event.getFormattedMessage()).contains("gelesen=2", "Fehler=1"));
      assertThat(capture.list)
          .anySatisfy(
              event ->
                  assertThat(event.getFormattedMessage())
                      .contains(IllegalStateException.class.getName()));
    } finally {
      logger.detachAppender(capture);
      capture.stop();
    }
  }

  private EffectivePermissions response(final UUID person) {
    return new EffectivePermissions(person, 1, List.of(), List.of(), Map.of());
  }

  @Test
  void incomplete_person_response_does_not_revoke_and_later_person_is_processed() {
    when(client.fetchPage(0))
        .thenReturn(
            List.of(
                new EffectivePermissions(present, 1, List.of(), null, Map.of()),
                response(missing)));
    when(client.fetchPage(1)).thenReturn(List.of());
    job.run();
    verify(writer, never()).apply(eq(present), any(), any());
    verify(writer).apply(eq(missing), any(), any());
    verify(client, never()).fetchPerson(present);
  }

  @Test
  void duplicate_or_unidentifiable_page_is_incomplete_for_absence_detection() {
    when(client.fetchPage(0)).thenReturn(List.of(response(present), response(present)));
    job.run();
    verify(writer, times(1)).apply(eq(present), any(), any());
    verify(client, never()).fetchPerson(any());
  }

  @Test
  void missing_person_200_restores_the_complete_returned_membership() {
    final UUID firm = UUID.randomUUID();
    when(pairs.findActivePersonRefs()).thenReturn(List.of(missing));
    when(client.fetchPage(0)).thenReturn(List.of());
    when(client.fetchPerson(missing))
        .thenReturn(
            Optional.of(
                new EffectivePermissions(
                    missing,
                    1,
                    List.of(),
                    List.of(firm),
                    Map.of(firm, List.of(TaskManagementPermissions.TASK_READ)))));
    job.run();
    verify(writer).apply(eq(missing), eq(Set.of(firm)), any());
  }

  @Test
  void empty_bulk_without_stored_pairs_has_no_write_or_single_fetch() {
    when(pairs.findActivePersonRefs()).thenReturn(List.of());
    when(client.fetchPage(0)).thenReturn(List.of());
    job.run();
    verifyNoInteractions(writer);
    verify(client, never()).fetchPerson(any());
  }
}
