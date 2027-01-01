package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.MasterDataResyncRow;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import io.keel.framework.integration.event.KsfEventProperties;
import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import jakarta.jms.Message;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/** Unerwartete Fehler nennen nur Ausnahmeklassen, niemals Meldungen oder Stacktraces. */
class MasterDataFailureLoggingTest {
  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID REF = UUID.randomUUID();
  private static final String PRIVATE_MARKER = "synthetic-private-login";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void processor_logs_nested_exception_types_without_messages(final boolean nightRun) {
    final MasterDataClient client = mock(MasterDataClient.class);
    final MasterDataWriter writer = mock(MasterDataWriter.class);
    when(client.fetchFirm(TENANT, REF)).thenThrow(failure());
    final MasterDataProcessor processor =
        new MasterDataProcessor(client, writer, mock(FirmReadRepository.class), "Europe/Berlin");
    assertSafeLog(
        MasterDataProcessor.class,
        () -> {
          if (nightRun) {
            processor.resync(Kind.FIRM, TENANT, REF);
          } else {
            processor.process(Kind.FIRM, TENANT, REF, 5);
          }
        });
    verify(writer).recordFailure(any(), eq("PROCESSING_ERROR"));
  }

  @Test
  void listener_logs_nested_header_failure_types_and_acknowledges() throws Exception {
    final KsfEventProperties properties = new KsfEventProperties();
    properties.setProfile("test");
    final Message message = mock(Message.class);
    when(message.getStringProperty(any())).thenThrow(failure());
    final MasterDataProcessor processor = mock(MasterDataProcessor.class);
    final MasterDataListener listener =
        new MasterDataListener(
            new NovaEventProfileGuard(properties), new MasterDataSignalGuard(), processor);
    assertSafeLog(MasterDataListener.class, () -> listener.onCompany(message));
    verifyNoInteractions(processor);
  }

  @Test
  void night_job_logs_nested_failure_types_and_continues() {
    final FirmReadRepository firms = mock(FirmReadRepository.class);
    final UserReadRepository users = mock(UserReadRepository.class);
    final TaskMasterDataSyncStateRepository states = mock(TaskMasterDataSyncStateRepository.class);
    final MasterDataProcessor processor = mock(MasterDataProcessor.class);
    final UUID next = UUID.randomUUID();
    when(firms.findAllForMasterDataResync())
        .thenReturn(
            List.of(new MasterDataResyncRow(TENANT, REF), new MasterDataResyncRow(next, next)));
    doThrow(failure()).when(processor).resync(Kind.FIRM, TENANT, REF);
    assertSafeLog(
        MasterDataResyncJob.class,
        () -> new MasterDataResyncJob(firms, users, states, processor, 1000000001L).run());
    verify(processor).resync(Kind.FIRM, next, next);
  }

  private static RuntimeException failure() {
    return new IllegalStateException(
        PRIVATE_MARKER,
        new IllegalArgumentException(
            PRIVATE_MARKER, new UnsupportedOperationException(PRIVATE_MARKER)));
  }

  private static void assertSafeLog(final Class<?> type, final Runnable operation) {
    final Logger logger = (Logger) LoggerFactory.getLogger(type);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      operation.run();
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
    assertThat(appender.list)
        .isNotEmpty()
        .allSatisfy(
            event -> {
              assertThat(event.getFormattedMessage()).doesNotContain(PRIVATE_MARKER);
              assertThat(event.getThrowableProxy()).isNull();
            });
    assertThat(appender.list)
        .anySatisfy(
            event ->
                assertThat(event.getFormattedMessage())
                    .contains(IllegalStateException.class.getName())
                    .contains(IllegalArgumentException.class.getName())
                    .contains(UnsupportedOperationException.class.getName()));
  }
}
