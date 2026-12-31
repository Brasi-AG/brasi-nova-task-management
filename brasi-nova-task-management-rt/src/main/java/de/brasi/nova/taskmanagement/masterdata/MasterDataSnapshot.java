package de.brasi.nova.taskmanagement.masterdata;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.keel.framework.api.model.EntityState;
import java.util.UUID;

/** Schmaler Snapshot-Vertrag; Application-Long-Ids werden nicht eingelesen. */
public final class MasterDataSnapshot {

  private MasterDataSnapshot() {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record State(String key) {
    public EntityState entityState() {
      return EntityState.valueOf(key);
    }
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record FirmSnapshot(
      UUID id,
      String name,
      String shortName,
      String abbreviation,
      @JsonProperty("modelState") State state) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record EmployeeSnapshot(
      UUID id,
      String name,
      String firstName,
      String loginName,
      @JsonProperty("modelState") State state) {
    public String fullName() {
      return ((firstName == null ? "" : firstName.trim()) + " " + name.trim()).trim();
    }
  }
}
