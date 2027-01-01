package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.keel.framework.integration.event.KsfEventProperties;
import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import io.keel.framework.integration.event.publish.NovaEventHeaders;
import jakarta.jms.ObjectMessage;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Empfang liest ausschliesslich gepruefte Header; ungueltige Signale werden bestaetigt. */
class MasterDataSignalTest {

  private static final UUID TENANT = UUID.randomUUID();
  private static final UUID REF = UUID.randomUUID();

  @Test
  void valid_headers_ignore_body_and_application_long_id() throws Exception {
    final ObjectMessage message = message(headers());
    final var signal = new MasterDataSignalGuard().parse(message, MasterDataRequest.Kind.FIRM);
    assertThat(signal).isPresent();
    assertThat(signal.orElseThrow().sourceRef()).isEqualTo(REF);
    assertThat(signal.orElseThrow().deliveryAttempt()).isEqualTo(1);
    verify(message, never()).getObject();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        NovaEventHeaders.EVENT_ID,
        NovaEventHeaders.TENANT_ID,
        NovaEventHeaders.AGGREGATE_ID,
        NovaEventHeaders.EVENT_NAME,
        NovaEventHeaders.AGGREGATE_TYPE,
        NovaEventHeaders.SEMANTICS
      })
  void every_required_header_is_checked(final String missing) throws Exception {
    final Map<String, String> headers = headers();
    headers.remove(missing);
    assertThat(new MasterDataSignalGuard().parse(message(headers), MasterDataRequest.Kind.FIRM))
        .isEmpty();
  }

  @Test
  void wrong_profile_or_invalid_headers_never_reach_processor() throws Exception {
    final KsfEventProperties properties = new KsfEventProperties();
    properties.setProfile("test");
    final MasterDataProcessor processor = mock(MasterDataProcessor.class);
    final MasterDataListener listener =
        new MasterDataListener(
            new NovaEventProfileGuard(properties), new MasterDataSignalGuard(), processor);
    final Map<String, String> foreign = headers();
    foreign.put(NovaEventHeaders.BRASI_PROFILE, "foreign");
    listener.onCompany(message(foreign));
    listener.onCompany(message(Map.of(NovaEventHeaders.BRASI_PROFILE, "test")));
    verify(processor, never()).process(any(), any(), any(), anyInt());
    listener.onCompany(message(headers()));
    verify(processor).process(eq(MasterDataRequest.Kind.FIRM), eq(TENANT), eq(REF), eq(1));
  }

  @Test
  void malformed_uuid_is_rejected_without_logging_its_contents() throws Exception {
    final Map<String, String> headers = headers();
    headers.put(NovaEventHeaders.AGGREGATE_ID, "1-1-1-1-1");
    assertThat(new MasterDataSignalGuard().parse(message(headers), MasterDataRequest.Kind.FIRM))
        .isEmpty();
  }

  private static Map<String, String> headers() {
    final Map<String, String> headers = new HashMap<>();
    headers.put(NovaEventHeaders.BRASI_PROFILE, "test");
    headers.put(NovaEventHeaders.EVENT_ID, UUID.randomUUID().toString());
    headers.put(NovaEventHeaders.TENANT_ID, TENANT.toString());
    headers.put(NovaEventHeaders.AGGREGATE_ID, REF.toString());
    headers.put(NovaEventHeaders.EVENT_NAME, "CompanyChanged");
    headers.put(NovaEventHeaders.AGGREGATE_TYPE, "Firm");
    headers.put(NovaEventHeaders.SEMANTICS, "FACT");
    return headers;
  }

  private static ObjectMessage message(final Map<String, String> headers) throws Exception {
    final ObjectMessage message = mock(ObjectMessage.class);
    when(message.getStringProperty(any())).thenAnswer(call -> headers.get(call.getArgument(0)));
    return message;
  }
}
