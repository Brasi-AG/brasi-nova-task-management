/**
 * Diese Datei ist urheberrechtlich geschützt. Alle Rechte vorbehalten.
 *
 * <p>Diese Datei und die darin enthaltenen Informationen dürfen ohne ausdrückliche schriftliche
 * Genehmigung der Brasi AG Krefeld weder ganz noch teilweise vervielfältigt, weitergegeben,
 * verteilt oder gespeichert werden.
 *
 * <p>Diese Datei ist nur für den internen Gebrauch bestimmt und darf nicht für andere Zwecke
 * verwendet werden.
 *
 * <p>Jede unautorisierte Nutzung, Vervielfältigung oder Verbreitung der Inhalte dieser Datei kann
 * zu straf- und zivilrechtlichen Maßnahmen führen.
 *
 * <p>© Brasi AG Krefeld, 2024. Alle Rechte vorbehalten.
 */
package de.brasi.nova.taskmanagement.configuration;

import de.brasi.nova.taskmanagement.openapi.TaskManagementOpenApiGroups;
import io.keel.framework.web.exception.NovaErrorKeys;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.info.Info;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI-Konfiguration fuer den Task-Management-Service. */
@Configuration
@Slf4j
@RequiredArgsConstructor
public class OpenApiConfig {

  private final ApplicationContext applicationContext;

  /** Ergaenzt die von KSF gelieferten 415-Antworten im Default-Dokument und in allen Gruppen. */
  @Bean
  GlobalOpenApiCustomizer unsupportedMediaTypeExamples() {
    return openApi -> {
      if (openApi.getPaths() == null) {
        return;
      }
      openApi
          .getPaths()
          .forEach(
              (path, item) -> {
                if (!path.startsWith("/api/v1/")) {
                  return;
                }
                item.readOperations()
                    .forEach(operation -> addUnsupportedMediaTypeExample(path, operation));
              });
    };
  }

  private static void addUnsupportedMediaTypeExample(final String path, final Operation operation) {
    if (operation.getResponses() == null) {
      return;
    }
    final var response = operation.getResponses().get("415");
    if (response == null || response.getContent() == null) {
      return;
    }
    final var json = response.getContent().get("application/json");
    if (json == null
        || json.getExample() != null
        || (json.getExamples() != null && !json.getExamples().isEmpty())) {
      return;
    }
    json.addExamples(
        "nicht-unterstuetzter-medientyp",
        new Example()
            .summary("Nicht unterstuetzter Content-Type der Anfrage")
            .description(
                "Gekuerzte ApiError-Antwort mit stabilen Feldern. message nennt den empfangenen"
                    + " und die unterstuetzten Medientypen; timestamp und optionale Diagnosefelder"
                    + " sind ausgelassen.")
            .value(
                Map.of(
                    "status",
                    415,
                    "error",
                    "Unsupported Media Type",
                    "path",
                    path.replace("{id}", "3f2b7c1e-8a4d-4e59-9c3a-0b1d2e3f4a5b"),
                    "errorKey",
                    NovaErrorKeys.MEDIA_TYPE_NOT_SUPPORTED)));
  }

  @Bean
  OpenAPI customOpenAPI() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Brasi Nova API Dokumentation")
                .version("v1.0")
                .description(
                    """
                        Willkommen zur zentralen **API-Dokumentation der Brasi Nova Plattform**.

                        Diese Dokumentation bietet einen vollständigen Überblick über alle **REST-basierten Schnittstellen**,
                        die zur Integration, Erweiterung und Nutzung der Geschäftslogik zur Verfügung stehen.

                        ---

                        ## Ziel dieser Dokumentation

                        Diese API-Dokumentation dient als **technisches Nachschlagewerk** und **fachliche Orientierung**
                        für Entwickler, Architekten und Systemintegratoren.

                        ---

                        ## Technologische Grundlagen

                        Die Brasi Nova Plattform basiert auf einer modularen **Microservice-Architektur**:

                        - **REST-konforme Endpunkte** mit klaren Ressourcennamen
                        - **HATEOAS** – jede Antwort enthält dynamische Links zu Folgeaktionen
                        - **Standardisierte CRUD- und Suchoperationen**
                        - **Versionierung über URL-Pfade** (z. B. `/api/v1/...`)
                        - **HAL+JSON** als Standardformat für Antwortobjekte
                        """));
  }

  /**
   * KSF-Swagger-UI-Landegruppe {@code overview}.
   *
   * <p>Die KSF-OpenAPI-UI ist per {@code brasi.openapi.ui.groups[0]=OVERVIEW} ({@code
   * KsfSwaggerGroup.OVERVIEW.id = "overview"}) auf eine springdoc-Gruppe namens {@code overview}
   * verdrahtet; fehlt diese, oeffnet die UI auf einem 404. Die fruehere {@code overview}-Gruppe
   * matchte faelschlich {@code /api/v1/overview} (kein Endpunkt -> leeres Dokument); hier auf die
   * tatsaechliche v1-REST-Flaeche {@code /api/v1/**} korrigiert (Pre-Release-Audit). Die anonyme
   * {@code all}-Gruppe entfaellt (war nicht referenziert).
   */
  @Bean
  GroupedOpenApi overviewGroup() {
    return GroupedOpenApi.builder().group("overview").pathsToMatch("/api/v1/**").build();
  }

  /**
   * Registriert die Task-Management-Gruppe unter der Scaffold-Gruppen-Id ({@link
   * TaskManagementOpenApiGroups#TASK_MANAGEMENT}) und matcht die gesamte v1-REST-Flaeche.
   *
   * <p>Damit ist die in {@code @ScaffoldSchemaConfig} referenzierte Gruppen-Id als {@link
   * GroupedOpenApi}-Bean registriert (Pre-Release-Audit, zuvor disjunkt). Wird von der KSF-UI ueber
   * {@code include-discovered-groups=true} zusaetzlich zur Landegruppe angeboten.
   */
  @Bean
  GroupedOpenApi taskManagementGroup() {
    return GroupedOpenApi.builder()
        .group(TaskManagementOpenApiGroups.TASK_MANAGEMENT)
        .pathsToMatch("/api/v1/**")
        .build();
  }

  // Hinweis: KEIN eigener PatchValueModelConverter-Bean mehr. KSF (ksf-web) stellt den
  // PatchValue<T>-ModelConverter seit 2.3.x selbst als @ConditionalOnMissingBean bereit
  // (io.keel.framework.web.openapi.KsfOpenApiConfig#patchValueModelConverter). Ein eigener Bean
  // gleichen Namens mit abweichendem Typ kollidierte (BeanDefinitionOverrideException) und wurde
  // entfernt; die vormalige service-lokale PatchValueModelConverter-Klasse entfaellt.
}
