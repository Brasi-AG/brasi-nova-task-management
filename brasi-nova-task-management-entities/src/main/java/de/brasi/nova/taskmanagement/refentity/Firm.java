package de.brasi.nova.taskmanagement.refentity;

import de.brasi.nova.taskmanagement.refentity.query.QFirm;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaFkScope;
import io.keel.framework.api.annotation.db.NovaQClass;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.annotation.db.NovaTenantRoot;
import io.keel.framework.api.model.NovaValidityEntity;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Lokaler Firmenstamm und Mandantenwurzel. Der Stammdaten-Abgleich schreibt ausschliesslich ueber
 * KSF; die EXTERNALID kommt aus Application, die interne Id aus der lokalen Sequenz. Kein Scaffold.
 */
@NovaTable(name = "PROD_FIRMA")
@NovaTenantRoot
@NovaQClass(QFirm.class)
@Getter
@Setter
@NoArgsConstructor
public class Firm extends NovaValidityEntity<Firm> {

  private static final long serialVersionUID = 1L;

  /** Firmenname (PROD_FIRMA.NAME). */
  @NovaColumn(name = "NAME")
  private String name;

  /** Kurzname (PROD_FIRMA.KURZNAME). */
  @NovaColumn(name = "KURZNAME")
  private String shortName;

  /** Kuerzel (PROD_FIRMA.KUERZEL). */
  @NovaColumn(name = "KUERZEL")
  private String abbreviation;

  /**
   * Verarbeitende Firma-ID (PROD_FIRMA.PROCESSING_FIRM_ID); global-scoped (systemweiter FK auf
   * PROD_FIRMA).
   */
  @NovaColumn(name = "PROCESSING_FIRM_ID", nullable = true)
  @NovaFkScope(mode = NovaFkScope.Mode.GLOBAL)
  private Long processingFirmId;
}
