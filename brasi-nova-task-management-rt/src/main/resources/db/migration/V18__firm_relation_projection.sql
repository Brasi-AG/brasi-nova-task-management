-- =============================================================================
-- V18 — TASK_VERBUND_FIRMA + TASK_KONZERN_KANTE + TASK_FIRMA_DIENSTLEISTER,
-- TASK_EREIGNIS_QUITTUNG.FIRMA_REF (Intake #153, Thema 2: read-only Projektion der
-- Firmenbeziehungen aus application, befuellt nur ueber den Firmenbeziehungs-Abgleich)
--
-- TASK_VERBUND_FIRMA: Kopf je Mandant und Firma. FIRMA_REF = UUID der Firma in application,
--   QUELL_VERSION = deren VERSION (0 = nie mit 200 gesehen), FIRMA_STATUS = deren ENTITY_STATUS,
--   DIENSTLEISTER_REF = aktueller Dienstleister. ABGERUFEN_AM = Abrufstart; spaeterer gewinnt.
--   ENTITY_STATUS ACTIVE = Abruf 200, DEACTIVE = Abruf 404.
-- TASK_KONZERN_KANTE: Konzern-Kanten (Mutter -> Tochter) je Mandant der beobachtenden Firma;
--   dieselbe Kante kann in zwei Mandanten liegen. GUELTIG_AB/GUELTIG_BIS (date, einschliesslich)
--   und KANTEN_STATUS aus application, ausgewertet beim Lesen. ENTITY_STATUS DEACTIVE = Kante
--   fehlte im letzten Abruf.
-- TASK_FIRMA_DIENSTLEISTER: Verlauf des Dienstleisters je Firma, von task-management selbst
--   mitgeschrieben (BEGINN einschliesslich, ENDE ausschliesslich, leer = laufend).
-- TASK_EREIGNIS_QUITTUNG.FIRMA_REF: betroffene Firma (nur FirmProviderChanged), sonst leer.
--
-- Basis: Nova-Tabellen-Template wie V15; FK TENANT_ID -> PROD_FIRMA(ID).
-- =============================================================================

SET QUOTED_IDENTIFIER ON;
SET ANSI_NULLS ON;
GO

CREATE TABLE [dbo].[TASK_VERBUND_FIRMA] (
    [ID]                bigint           NOT NULL,
    [ENTITY_STATUS]     nvarchar(255)    NOT NULL,
    [ANGELEGT_VON]      nvarchar(255)    NOT NULL,
    [AKTUALISIERT_VON]  nvarchar(255)    NULL,
    [GELOESCHT_VON]     nvarchar(255)    NULL,
    [ANGELEGT_AM]       datetime2(7)     NOT NULL,
    [AKTUALISIERT_AM]   datetime2(7)     NULL,
    [GELOESCHT_AM]      datetime2(7)     NULL,
    [EXTERNALID]        uniqueidentifier NOT NULL,
    [VERSION]           int              NOT NULL,
    [TENANT_ID]         bigint           NOT NULL,
    -- Fachliche Spalten
    [FIRMA_REF]         uniqueidentifier NOT NULL,
    [QUELL_VERSION]     int              NOT NULL,
    [FIRMA_STATUS]      nvarchar(255)    NULL,
    [DIENSTLEISTER_REF] uniqueidentifier NULL,
    [ABGERUFEN_AM]      datetime2(7)     NOT NULL,
    CONSTRAINT [PK_TASK_VERBUND_FIRMA] PRIMARY KEY CLUSTERED ([ID] ASC),
    CONSTRAINT [UQ_TASK_VERBUND_FIRMA_EXTERNALID] UNIQUE ([EXTERNALID]),
    CONSTRAINT [UQ_TASK_VERBUND_FIRMA_REF] UNIQUE ([TENANT_ID], [FIRMA_REF]),
    CONSTRAINT [FK_TASK_VERBUND_FIRMA_Firma] FOREIGN KEY ([TENANT_ID])
        REFERENCES [dbo].[PROD_FIRMA] ([ID])
)
GO
ALTER TABLE [dbo].[TASK_VERBUND_FIRMA] ADD DEFAULT ('ACTIVE')      FOR [ENTITY_STATUS]
GO
ALTER TABLE [dbo].[TASK_VERBUND_FIRMA] ADD DEFAULT (suser_sname()) FOR [ANGELEGT_VON]
GO
ALTER TABLE [dbo].[TASK_VERBUND_FIRMA] ADD DEFAULT (getdate())     FOR [ANGELEGT_AM]
GO
ALTER TABLE [dbo].[TASK_VERBUND_FIRMA] ADD DEFAULT (newid())       FOR [EXTERNALID]
GO
ALTER TABLE [dbo].[TASK_VERBUND_FIRMA] ADD DEFAULT ((1))           FOR [VERSION]
GO

CREATE NONCLUSTERED INDEX [IX_TASK_VERBUND_FIRMA_REF]
    ON [dbo].[TASK_VERBUND_FIRMA] ([FIRMA_REF], [ENTITY_STATUS])
GO

CREATE TABLE [dbo].[TASK_KONZERN_KANTE] (
    [ID]                bigint           NOT NULL,
    [ENTITY_STATUS]     nvarchar(255)    NOT NULL,
    [ANGELEGT_VON]      nvarchar(255)    NOT NULL,
    [AKTUALISIERT_VON]  nvarchar(255)    NULL,
    [GELOESCHT_VON]     nvarchar(255)    NULL,
    [ANGELEGT_AM]       datetime2(7)     NOT NULL,
    [AKTUALISIERT_AM]   datetime2(7)     NULL,
    [GELOESCHT_AM]      datetime2(7)     NULL,
    [EXTERNALID]        uniqueidentifier NOT NULL,
    [VERSION]           int              NOT NULL,
    [TENANT_ID]         bigint           NOT NULL,
    -- Fachliche Spalten
    [KANTE_REF]         uniqueidentifier NOT NULL,
    [MUTTER_REF]        uniqueidentifier NOT NULL,
    [TOCHTER_REF]       uniqueidentifier NOT NULL,
    [VERBUNDART_REF]    uniqueidentifier NULL,
    [KANTEN_STATUS]     nvarchar(255)    NULL,
    [GUELTIG_AB]        date             NULL,
    [GUELTIG_BIS]       date             NULL,
    [QUELL_VERSION]     int              NOT NULL,
    [ABGERUFEN_AM]      datetime2(7)     NOT NULL,
    CONSTRAINT [PK_TASK_KONZERN_KANTE] PRIMARY KEY CLUSTERED ([ID] ASC),
    CONSTRAINT [UQ_TASK_KONZERN_KANTE_EXTERNALID] UNIQUE ([EXTERNALID]),
    CONSTRAINT [UQ_TASK_KONZERN_KANTE_REF] UNIQUE ([TENANT_ID], [KANTE_REF]),
    CONSTRAINT [FK_TASK_KONZERN_KANTE_Firma] FOREIGN KEY ([TENANT_ID])
        REFERENCES [dbo].[PROD_FIRMA] ([ID])
)
GO
ALTER TABLE [dbo].[TASK_KONZERN_KANTE] ADD DEFAULT ('ACTIVE')      FOR [ENTITY_STATUS]
GO
ALTER TABLE [dbo].[TASK_KONZERN_KANTE] ADD DEFAULT (suser_sname()) FOR [ANGELEGT_VON]
GO
ALTER TABLE [dbo].[TASK_KONZERN_KANTE] ADD DEFAULT (getdate())     FOR [ANGELEGT_AM]
GO
ALTER TABLE [dbo].[TASK_KONZERN_KANTE] ADD DEFAULT (newid())       FOR [EXTERNALID]
GO
ALTER TABLE [dbo].[TASK_KONZERN_KANTE] ADD DEFAULT ((1))           FOR [VERSION]
GO

CREATE NONCLUSTERED INDEX [IX_TASK_KONZERN_KANTE_MUTTER]
    ON [dbo].[TASK_KONZERN_KANTE] ([TENANT_ID], [MUTTER_REF])
GO
CREATE NONCLUSTERED INDEX [IX_TASK_KONZERN_KANTE_TOCHTER]
    ON [dbo].[TASK_KONZERN_KANTE] ([TENANT_ID], [TOCHTER_REF])
GO
CREATE NONCLUSTERED INDEX [IX_TASK_KONZERN_KANTE_KANTE]
    ON [dbo].[TASK_KONZERN_KANTE] ([KANTE_REF])
GO

CREATE TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] (
    [ID]                bigint           NOT NULL,
    [ENTITY_STATUS]     nvarchar(255)    NOT NULL,
    [ANGELEGT_VON]      nvarchar(255)    NOT NULL,
    [AKTUALISIERT_VON]  nvarchar(255)    NULL,
    [GELOESCHT_VON]     nvarchar(255)    NULL,
    [ANGELEGT_AM]       datetime2(7)     NOT NULL,
    [AKTUALISIERT_AM]   datetime2(7)     NULL,
    [GELOESCHT_AM]      datetime2(7)     NULL,
    [EXTERNALID]        uniqueidentifier NOT NULL,
    [VERSION]           int              NOT NULL,
    [TENANT_ID]         bigint           NOT NULL,
    -- Fachliche Spalten
    [FIRMA_REF]         uniqueidentifier NOT NULL,
    [DIENSTLEISTER_REF] uniqueidentifier NOT NULL,
    [BEGINN]            datetime2(7)     NOT NULL,
    [ENDE]              datetime2(7)     NULL,
    CONSTRAINT [PK_TASK_FIRMA_DIENSTLEISTER] PRIMARY KEY CLUSTERED ([ID] ASC),
    CONSTRAINT [UQ_TASK_FIRMA_DIENSTLEISTER_EXTERNALID] UNIQUE ([EXTERNALID]),
    CONSTRAINT [FK_TASK_FIRMA_DIENSTLEISTER_Firma] FOREIGN KEY ([TENANT_ID])
        REFERENCES [dbo].[PROD_FIRMA] ([ID]),
    CONSTRAINT [CHK_TASK_FIRMA_DIENSTLEISTER_ZEITRAUM]
        CHECK ([ENDE] IS NULL OR [ENDE] >= [BEGINN])
)
GO
ALTER TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] ADD DEFAULT ('ACTIVE')      FOR [ENTITY_STATUS]
GO
ALTER TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] ADD DEFAULT (suser_sname()) FOR [ANGELEGT_VON]
GO
ALTER TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] ADD DEFAULT (getdate())     FOR [ANGELEGT_AM]
GO
ALTER TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] ADD DEFAULT (newid())       FOR [EXTERNALID]
GO
ALTER TABLE [dbo].[TASK_FIRMA_DIENSTLEISTER] ADD DEFAULT ((1))           FOR [VERSION]
GO

-- Hoechstens ein laufender Zeitraum je Mandant und Firma.
CREATE UNIQUE NONCLUSTERED INDEX [UX_TASK_FIRMA_DIENSTLEISTER_OFFEN]
    ON [dbo].[TASK_FIRMA_DIENSTLEISTER] ([TENANT_ID], [FIRMA_REF])
    WHERE [ENDE] IS NULL
GO
CREATE NONCLUSTERED INDEX [IX_TASK_FIRMA_DIENSTLEISTER_FIRMA]
    ON [dbo].[TASK_FIRMA_DIENSTLEISTER] ([FIRMA_REF], [BEGINN])
GO

-- Neue Spalte an vorhandener Tabelle: nur anlegen, wenn sie fehlt (Vorbild V13).
IF COL_LENGTH(N'dbo.TASK_EREIGNIS_QUITTUNG', N'FIRMA_REF') IS NULL
    ALTER TABLE [dbo].[TASK_EREIGNIS_QUITTUNG] ADD [FIRMA_REF] uniqueidentifier NULL;
GO
