-- =============================================================================
-- V19 — Verbund-Tags (Intake #153, Thema 4, Ebene 2)
--
-- TASK_TAG: neben den globalen Tags (TENANT_ID = 0) gibt es Verbund-Tags. Ihr TENANT_ID ist der
--   Eigentuemer, die oberste Mutter des Konzerns (PROD_FIRMA.ID) zum Zeitpunkt der Anlage. Der
--   CHECK auf TENANT_ID = 0 entfaellt, stattdessen TENANT_ID >= 0. Kein FK auf PROD_FIRMA, weil
--   TENANT_ID = 0 keine Firma ist. Index (TENANT_ID, ENTITY_STATUS) fuer die Verbund-Listen.
-- TASK_TAG_ASSIGNMENT.SETZENDE_FIRMA_ID: Firma, die die Zuordnung gesetzt hat. Bestand wird mit
--   dem Mandanten der Aufgabe (TENANT_ID) befuellt, danach NOT NULL und FK auf PROD_FIRMA(ID).
-- =============================================================================

SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
GO

ALTER TABLE [dbo].[TASK_TAG] DROP CONSTRAINT [CHK_TASK_TAG_GLOBAL];
GO

ALTER TABLE [dbo].[TASK_TAG] WITH CHECK
    ADD CONSTRAINT [CHK_TASK_TAG_OWNER] CHECK ([TENANT_ID] >= 0);
GO

CREATE NONCLUSTERED INDEX [IX_TASK_TAG_TENANT_STATUS]
    ON [dbo].[TASK_TAG] ([TENANT_ID], [ENTITY_STATUS]);
GO

ALTER TABLE [dbo].[TASK_TAG_ASSIGNMENT] ADD [SETZENDE_FIRMA_ID] bigint NULL;
GO

UPDATE [dbo].[TASK_TAG_ASSIGNMENT]
   SET [SETZENDE_FIRMA_ID] = [TENANT_ID]
 WHERE [SETZENDE_FIRMA_ID] IS NULL;
GO

ALTER TABLE [dbo].[TASK_TAG_ASSIGNMENT] ALTER COLUMN [SETZENDE_FIRMA_ID] bigint NOT NULL;
GO

ALTER TABLE [dbo].[TASK_TAG_ASSIGNMENT] WITH CHECK
    ADD CONSTRAINT [FK_TASK_TAG_ASSIGNMENT_SetzendeFirma] FOREIGN KEY ([SETZENDE_FIRMA_ID])
    REFERENCES [dbo].[PROD_FIRMA] ([ID]);
GO
