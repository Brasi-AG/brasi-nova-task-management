package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.FirmSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.State;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Abruffehler erreichen keinen Stammsatz-Schreibweg; fehlende Firmen werden zuerst uebernommen. */
class MasterDataProcessorTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID REF = UUID.randomUUID();
  private final MasterDataClient client = mock(MasterDataClient.class);
  private final MasterDataWriter writer = mock(MasterDataWriter.class);
  private final FirmReadRepository firms = mock(FirmReadRepository.class);
  private final MasterDataProcessor processor =
      new MasterDataProcessor(
          client,
          writer,
          firms,
          Clock.fixed(Instant.parse("2026-12-31T10:00:00Z"), ZoneId.of("Europe/Berlin")));

  @Test
  void missing_firm_is_fetched_and_written_before_employee() {
    final var employee = new EmployeeSnapshot(REF, "Test", "Anna", "test", new State("ACTIVE"));
    final var company = new FirmSnapshot(TENANT, "IT Firma", null, null, new State("ACTIVE"));
    when(client.fetchEmployee(TENANT, REF)).thenReturn(employee);
    when(firms.findByUuid(TENANT.toString())).thenReturn(Optional.empty());
    when(client.fetchFirm(TENANT, TENANT)).thenReturn(company);
    processor.process(Kind.EMPLOYEE, TENANT, REF, 1);
    final var order = inOrder(client, writer);
    order.verify(client).fetchEmployee(TENANT, REF);
    order.verify(client).fetchFirm(TENANT, TENANT);
    order.verify(writer).applyFirm(any(), eq(company));
    order.verify(writer).applyEmployee(any(), eq(employee));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"HTTP_401", "HTTP_403", "HTTP_404", "HTTP_500", "HTTP_503", "TRANSPORT_ERROR"})
  void failed_firm_fetch_never_changes_master_data(final String code) {
    when(client.fetchFirm(TENANT, REF)).thenThrow(new MasterDataFetchException(code));
    assertThatThrownBy(() -> processor.process(Kind.FIRM, TENANT, REF, 4))
        .isInstanceOf(MasterDataFetchException.class);
    verify(writer, never()).applyFirm(any(), any());
    verify(writer, never()).applyEmployee(any(), any());
    verify(writer, never()).recordFailure(any(), any());
    processor.process(Kind.FIRM, TENANT, REF, 5);
    verify(writer).recordFailure(any(), eq(code));
  }

  @ParameterizedTest
  @ValueSource(strings = {"HTTP_401", "HTTP_403", "HTTP_404", "HTTP_500", "TRANSPORT_ERROR"})
  void failed_employee_fetch_never_changes_master_data(final String code) {
    when(client.fetchEmployee(TENANT, REF)).thenThrow(new MasterDataFetchException(code));
    processor.resync(Kind.EMPLOYEE, TENANT, REF);
    verify(writer, never()).applyFirm(any(), any());
    verify(writer, never()).applyEmployee(any(), any());
    verify(writer).recordFailure(any(), eq(code));
  }
}
