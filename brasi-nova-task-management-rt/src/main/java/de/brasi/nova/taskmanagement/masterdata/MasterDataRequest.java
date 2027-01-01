package de.brasi.nova.taskmanagement.masterdata;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/** Ein Abruf mit festem Startzeitpunkt; Ereignis- und Application-Long-Ids sind wirkungslos. */
public record MasterDataRequest(
    Kind kind, UUID tenantRef, UUID sourceRef, LocalDateTime startedAt) {
  public MasterDataRequest {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(tenantRef, "tenantRef");
    Objects.requireNonNull(sourceRef, "sourceRef");
    Objects.requireNonNull(startedAt, "startedAt");
  }

  public enum Kind {
    FIRM,
    EMPLOYEE
  }
}
