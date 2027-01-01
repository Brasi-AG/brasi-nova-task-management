package de.brasi.nova.taskmanagement.personfirm;

/** Gemeinsame Auswahlregel fuer den Benutzeralias b; der Mandant bleibt kontextgebunden. */
public final class PersonFirmEligibilitySql {
  private PersonFirmEligibilitySql() {}

  public static final String STANDARD =
      "(b.TENANT_ID = :tenantId OR (:personFirmSyncEnabled = 1 AND EXISTS"
          + " (SELECT 1 FROM TASK_PERSON_FIRMA pf WHERE pf.PERSON_REF = b.EXTERNALID"
          + " AND pf.TENANT_ID = :tenantId AND pf.ENTITY_STATUS = 'ACTIVE')))";
  public static final String MSSQL =
      "(b.TENANT_ID = :tenantId OR (:personFirmSyncEnabled = 1 AND EXISTS"
          + " (SELECT 1 FROM [dbo].[TASK_PERSON_FIRMA] pf WHERE pf.PERSON_REF = b.EXTERNALID"
          + " AND pf.TENANT_ID = :tenantId AND pf.ENTITY_STATUS = 'ACTIVE')))";
}
