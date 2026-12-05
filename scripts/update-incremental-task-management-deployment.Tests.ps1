# Pester-Tests (ab 5.6, Windows PowerShell 5.1) fuer den inkrementellen Thin-JAR-Updater neben dieser Datei:
# Manifestpruefung, Loeschschutz, Laufsperre und Abschlusspruefung des Stagings. Muster:
# keel-platform-infrastructure, scripts/update-incremental-kpl-deployment.Tests.ps1. Alles laeuft unter TestDrive;
# gh, Dienste und HTTP sind Attrappen.
#
# testdata/deployment-manifest.json ist ein echtes Manifest des DeploymentDistBuilder, nicht nachgebaut: Asset des
# Releases snapshot-task-management-rt-45438992289 (developer d79501b), SHA-256 des Assets
# 603b1c18985773578b8e6abdf7cfc0a3be03579d2f118a32754b76432fecf1ad.
BeforeAll {
  $ErrorActionPreference = "Stop"

  function Get-TestSha256([string]$Path) {
    (Get-FileHash -Algorithm SHA256 -LiteralPath $Path).Hash.ToLowerInvariant()
  }

  # Gueltiger Hash (64 Hex-Zeichen, klein) aus einer lesbaren Bezeichnung; der Updater prueft die Form jedes Manifest-Hashs
  function Get-LabelSha256([string]$Label) {
    $digest = [System.Security.Cryptography.SHA256]::Create()
    try {
      return ([BitConverter]::ToString($digest.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($Label))) -replace "-", "").ToLowerInvariant()
    } finally {
      $digest.Dispose()
    }
  }

  function New-FakeGhDownloadCommand([string]$Root) {
    $bin = Join-Path $Root "bin"
    $store = Join-Path $Root "store"
    New-Item -ItemType Directory -Force -Path $bin, $store | Out-Null
    $gh = Join-Path $bin "gh.cmd"
    @"
@echo off
setlocal enabledelayedexpansion
echo %*>> "%GH_FAKE_LOG%"
if "%1 %2"=="release download" (
  set tag=%3
  shift
  shift
  shift
  :loop
  if "%1"=="--pattern" set pattern=%2
  if "%1"=="--dir" set outdir=%2
  shift
  if not "%1"=="" goto loop
  copy /Y "%GH_FAKE_STORE%\!tag!\!pattern!" "!outdir!\!pattern!" >nul
  exit /b %ERRORLEVEL%
)
exit /b 99
"@ | Set-Content -LiteralPath $gh -Encoding ASCII
    @{
      Bin = $bin
      Store = $store
      Log = Join-Path $Root "gh.log"
    }
  }

  $script:UpdaterPath = $PSCommandPath.Replace(".Tests.ps1", ".ps1")
  $script:RealManifestPath = Join-Path $PSScriptRoot "testdata\deployment-manifest.json"

  function Invoke-Updater([hashtable]$Arguments) {
    $result = @{ Output = ""; Failure = $null }
    # Ausgabe zeilenweise sammeln, damit sie auch bei einem Abbruch des Updaters erhalten bleibt
    $lines = New-Object System.Collections.Generic.List[object]
    try {
      & $script:UpdaterPath @Arguments 6>&1 | ForEach-Object { $lines.Add($_) }
    } catch {
      $result.Failure = $_.Exception.Message
    }
    $result.Output = [string]($lines.ToArray() | Out-String)
    return $result
  }

  # Liest Funktionen per AST aus dem Updater, damit Einzeltests sie ohne Updater-Lauf einbinden koennen
  function Get-UpdaterFunctions([string[]]$Names) {
    $tokens = $null
    $parseErrors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile($script:UpdaterPath, [ref]$tokens, [ref]$parseErrors)
    return @($ast.FindAll({
          param($node)
          $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $Names -contains $node.Name
        }, $true))
  }

  $global:UpdaterCalls = New-Object System.Collections.Generic.List[string]
}

AfterAll {
  Remove-Variable UpdaterCalls -Scope Global -ErrorAction SilentlyContinue
}

Describe "incremental updater Windows PowerShell compatibility" {
  # Ohne BOM liest Windows PowerShell 5.1 die Datei als ANSI; Nicht-ASCII-Zeichen wuerden still veraendert
  It "parses without errors and contains only ASCII" {
    $tokens = $null
    $parseErrors = $null
    $null = [System.Management.Automation.Language.Parser]::ParseFile($script:UpdaterPath, [ref]$tokens, [ref]$parseErrors)
    @($parseErrors).Count | Should -Be 0
    @([System.IO.File]::ReadAllBytes($script:UpdaterPath) | Where-Object { $_ -gt 127 }).Count | Should -Be 0
  }
}

Describe "incremental updater with a real DeploymentDistBuilder manifest" {
  BeforeAll {
    function New-RealManifestFixture([string]$Name, [scriptblock]$Mutate) {
      $base = Join-Path $TestDrive $Name
      $assets = Join-Path $base "assets"
      New-Item -ItemType Directory -Force -Path $assets | Out-Null
      $manifest = Get-Content -Raw -LiteralPath $script:RealManifestPath | ConvertFrom-Json
      $target = Join-Path $assets "deployment-manifest.json"
      if ($Mutate) {
        & $Mutate $manifest
        $manifest | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $target -Encoding UTF8
      } else {
        Copy-Item -LiteralPath $script:RealManifestPath -Destination $target
      }
      @{ Root = (Join-Path $base "svc"); Assets = $assets; Manifest = $manifest }
    }
  }

  It "accepts the real manifest and prints the plan" {
    $fixture = New-RealManifestFixture "real-valid"

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets; DryRun = $true }

    $result.Failure | Should -BeNullOrEmpty
    $result.Output | Should -Match "Remote manifest:"
    $result.Output | Should -Match ("application sha256: " + $fixture.Manifest.applicationArtifact.sha256)
    $result.Output | Should -Match "Installed manifest:"
    $result.Output | Should -Match "third-party-dependencies: DOWNLOAD"
  }

  It "rejects the real manifest once <case>" -ForEach @(
    @{ case = "contentSha256 leaves the cache"; mutate = { param($m) $m.bundles[0].contentSha256 = '..\..\_deploy' } },
    @{ case = "the last file path leaves the staging"; mutate = { param($m) $m.files[$m.files.Count - 1].path = 'lib/../../winsw/x.xml' } },
    @{ case = "a library entry is removed while the counters stay"; mutate = { param($m) $first = @($m.files | Where-Object { $_.classification -ne 'application' })[0]; $m.files = @($m.files | Where-Object { $_.path -ne $first.path }) } },
    @{ case = "a library entry is added while the counters stay"; mutate = { param($m) $first = @($m.files | Where-Object { $_.classification -ne 'application' })[0]; $m.files = @($m.files) + [pscustomobject]@{ path = 'lib/zz-extra.jar'; fileName = 'zz-extra.jar'; classification = $first.classification; sha256 = $first.sha256; size = $first.size } } },
    @{ case = "summary.fileCount is raised by one"; mutate = { param($m) $m.summary.fileCount = $m.summary.fileCount + 1 } },
    @{ case = "a bundle fileCount is lowered by one"; mutate = { param($m) $m.bundles[1].fileCount = $m.bundles[1].fileCount - 1 } },
    @{ case = "schemaVersion is raised to 2"; mutate = { param($m) $m.schemaVersion = 2 } },
    @{ case = "schemaVersion is given as text"; mutate = { param($m) $m.schemaVersion = "1" } },
    @{ case = "schemaVersion is removed"; mutate = { param($m) $m.PSObject.Properties.Remove("schemaVersion") } },
    @{ case = "the application entry in files carries another sha256"; mutate = { param($m) (@($m.files | Where-Object { $_.classification -eq 'application' })[0]).sha256 = (Get-LabelSha256 'other-application') } },
    @{ case = "the application entry in files carries another size"; mutate = { param($m) $f = @($m.files | Where-Object { $_.classification -eq 'application' })[0]; $f.size = $f.size + 1 } },
    @{ case = "a null entry sits in files next to valid entries"; mutate = { param($m) $m.files = @($m.files[0]) + @($null) + @($m.files[1..($m.files.Count - 1)]) } },
    @{ case = "files is null"; mutate = { param($m) $m.files = $null } },
    @{ case = "files is removed"; mutate = { param($m) $m.PSObject.Properties.Remove("files") } }
  ) {
    $fixture = New-RealManifestFixture ("real-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets; DryRun = $true }

    $result.Failure | Should -Match "Manifest ungueltig"
    $result.Output | Should -Not -Match "Remote manifest:"
  }
}

Describe "incremental updater manifest validation and run lock" {
  BeforeAll {
    $script:OriginalPath = $env:PATH

    # Dienstordner <Name>\svc mit altem Stand, Opferordner <Name>\_deploy daneben (Ziel von ..\..\_deploy aus dem Cache),
    # Manifest mit drei Bundles und einer lib-Datei (Drittanbieter), gh-Attrappe mit Tag "tag-1".
    # -WithCache legt den passenden Cache an (gueltiger Lauf ohne Bundle-Download).
    function New-ValidationFixture([string]$Name, [scriptblock]$Mutate, [switch]$WithCache) {
      $base = Join-Path $TestDrive $Name
      $root = Join-Path $base "svc"
      $assets = Join-Path $base "assets"
      $victim = Join-Path $base "_deploy"
      New-Item -ItemType Directory -Force -Path $assets, (Join-Path $root "current"), $victim | Out-Null
      Set-Content -LiteralPath (Join-Path $root "current\sentinel.txt") -Value "previous release" -Encoding ASCII
      Set-Content -LiteralPath (Join-Path $victim "keep.txt") -Value "keep" -Encoding ASCII
      $app = Join-Path $assets "app.jar"
      Set-Content -LiteralPath $app -Value "new application" -Encoding ASCII
      $dependency = Join-Path $base "dep.jar"
      Set-Content -LiteralPath $dependency -Value "third-party dependency" -Encoding ASCII
      $manifest = @{
        schemaVersion = 1
        applicationArtifact = @{ path = "application/app.jar"; fileName = "app.jar"; sha256 = Get-TestSha256 $app; size = (Get-Item $app).Length }
        bundles = @(
          @{ classification = "snapshot-dependencies"; fileName = "snapshot.zip"; assetName = "snapshot.zip"; release = "deployment-content-store"
             contentSha256 = (Get-LabelSha256 "v-snapshot"); sha256 = (Get-LabelSha256 "v-snapshot-zip"); artifactSha256 = (Get-LabelSha256 "v-snapshot-zip"); size = 0; fileCount = 0 },
          @{ classification = "internal-dependencies"; fileName = "internal.zip"; assetName = "internal.zip"; release = "deployment-content-store"
             contentSha256 = (Get-LabelSha256 "v-internal"); sha256 = (Get-LabelSha256 "v-internal-zip"); artifactSha256 = (Get-LabelSha256 "v-internal-zip"); size = 0; fileCount = 0 },
          @{ classification = "third-party-dependencies"; fileName = "third.zip"; assetName = "third.zip"; release = "deployment-content-store"
             contentSha256 = (Get-LabelSha256 "v-third"); sha256 = (Get-LabelSha256 "v-third-zip"); artifactSha256 = (Get-LabelSha256 "v-third-zip"); size = 0; fileCount = 1 }
        )
        files = @(
          @{ path = "application/app.jar"; fileName = "app.jar"; classification = "application"; sha256 = Get-TestSha256 $app; size = (Get-Item $app).Length },
          @{ path = "lib/dep.jar"; fileName = "dep.jar"; classification = "third-party-dependencies"; sha256 = Get-TestSha256 $dependency; size = (Get-Item $dependency).Length }
        )
        summary = @{ fileCount = 2 }
      }
      $object = $manifest | ConvertTo-Json -Depth 10 | ConvertFrom-Json
      if ($Mutate) { & $Mutate $object }
      $object | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $assets "deployment-manifest.json") -Encoding UTF8
      if ($WithCache) {
        foreach ($label in @("v-snapshot", "v-internal")) {
          New-Item -ItemType Directory -Force -Path (Join-Path $root ("cache\" + (Get-LabelSha256 $label))) | Out-Null
        }
        $cachedLib = Join-Path $root ("cache\" + (Get-LabelSha256 "v-third") + "\lib")
        New-Item -ItemType Directory -Force -Path $cachedLib | Out-Null
        Copy-Item -LiteralPath $dependency -Destination (Join-Path $cachedLib "dep.jar")
      }
      $gh = New-FakeGhDownloadCommand (Join-Path $base "gh")
      $tagDir = Join-Path $gh.Store "tag-1"
      New-Item -ItemType Directory -Force -Path $tagDir | Out-Null
      Copy-Item -Path (Join-Path $assets "*") -Destination $tagDir
      # Attrappe vor jedem echten gh; AfterEach stellt den Suchpfad wieder her
      $env:PATH = $gh.Bin + ";" + $script:OriginalPath
      $env:GH_FAKE_STORE = $gh.Store
      $env:GH_FAKE_LOG = $gh.Log
      @{ Root = $root; Victim = $victim; GhLog = $gh.Log; Store = $tagDir; Lock = (Join-Path $root ".deploy.lock") }
    }

    function Get-LibBundle([object]$Manifest) {
      @($Manifest.bundles) | Where-Object { $_.classification -eq "third-party-dependencies" } | Select-Object -First 1
    }

    function Get-LibFile([object]$Manifest) {
      @($Manifest.files) | Where-Object { $_.classification -eq "third-party-dependencies" } | Select-Object -First 1
    }

    function Get-ApplicationFile([object]$Manifest) {
      @($Manifest.files) | Where-Object { $_.classification -eq "application" } | Select-Object -First 1
    }

    # Entfernt den Anwendungseintrag aus files[]; applicationArtifact bleibt stehen
    function Remove-ApplicationFile([object]$Manifest) {
      $Manifest.files = @(@($Manifest.files) | Where-Object { $_.classification -ne "application" })
    }

    # Haengt einen weiteren files[]-Eintrag mit Pfad und Klasse an; Groesse und Hash stammen von der lib-Datei
    function Add-ManifestFile([object]$Manifest, [string]$Path, [string]$Classification) {
      $source = Get-LibFile $Manifest
      $copy = [pscustomobject]@{ path = $Path; fileName = "dep.jar"; classification = $Classification; sha256 = $source.sha256; size = $source.size }
      $Manifest.files = @($Manifest.files) + $copy
    }

    # Nimmt den files[]-Eintrag mit diesem Pfad heraus; die Zaehler im Manifest bleiben stehen
    function Remove-ManifestFile([object]$Manifest, [string]$Path) {
      $Manifest.files = @(@($Manifest.files) | Where-Object { $_.path -ne $Path })
    }

    function Invoke-ValidationUpdater([hashtable]$Fixture, [switch]$DryRun) {
      $arguments = @{ DeploymentRoot = $Fixture.Root; Repository = "owner/repo"; Tag = "tag-1"; ServiceName = "svc"; HealthUrl = "http://localhost:60001/health" }
      if ($DryRun) { $arguments["DryRun"] = $true }
      # Remove-Item nur um den Aufruf herum mitschreiben; die echte Loeschung laeuft weiter
      function global:Remove-Item {
        param([string]$LiteralPath, [switch]$Recurse, [switch]$Force, [object]$ErrorAction)
        $global:UpdaterCalls.Add("Remove $LiteralPath")
        Microsoft.PowerShell.Management\Remove-Item @PSBoundParameters
      }
      try {
        return Invoke-Updater $arguments
      } finally {
        Microsoft.PowerShell.Management\Remove-Item Function:\Remove-Item -Force -ErrorAction SilentlyContinue
      }
    }

    function Get-GhLogLines([string]$Log) {
      if (-not (Test-Path -LiteralPath $Log -PathType Leaf)) { return @() }
      return @(Get-Content -LiteralPath $Log | Where-Object { $_ })
    }
  }

  BeforeEach {
    $global:UpdaterCalls.Clear()
    $global:UpdaterServiceStatus = "Running"
    function global:Get-Service {
      param([string]$Name, [object]$ErrorAction)
      $service = [pscustomobject]@{ Name = $Name; Status = $global:UpdaterServiceStatus; DependentServices = @() }
      $service | Add-Member -MemberType ScriptMethod -Name WaitForStatus -Value { param($status, $timeout) }
      return $service
    }
    function global:Stop-Service {
      param([string]$Name, [switch]$Force, [object]$ErrorAction)
      $global:UpdaterCalls.Add("Stop $Name")
      $global:UpdaterServiceStatus = "Stopped"
    }
    function global:Start-Service {
      param([string]$Name, [object]$ErrorAction)
      $global:UpdaterCalls.Add("Start $Name")
      $global:UpdaterServiceStatus = "Running"
    }
    function global:Invoke-WebRequest {
      param([string]$Uri, [switch]$UseBasicParsing, [int]$TimeoutSec)
      [pscustomobject]@{ StatusCode = 200; Content = '{"status":"UP"}' }
    }
  }

  AfterEach {
    $env:PATH = $script:OriginalPath
    Remove-Item Function:\Get-Service, Function:\Stop-Service, Function:\Start-Service, Function:\Invoke-WebRequest -Force -ErrorAction SilentlyContinue
    Remove-Item Env:\GH_FAKE_STORE, Env:\GH_FAKE_LOG -ErrorAction SilentlyContinue
    Remove-Variable UpdaterServiceStatus -Scope Global -ErrorAction SilentlyContinue
    $global:UpdaterCalls.Clear()
  }

  It "rejects a manifest with <case> before any cache, staging, download, delete or stop" -ForEach @(
    @{ case = "contentSha256 mit Pfadausbruch"; mutate = { param($m) (Get-LibBundle $m).contentSha256 = '..\..\_deploy' } },
    @{ case = "contentSha256 in Grossbuchstaben"; mutate = { param($m) $b = Get-LibBundle $m; $b.contentSha256 = $b.contentSha256.ToUpperInvariant() } },
    @{ case = "contentSha256 zu kurz"; mutate = { param($m) (Get-LibBundle $m).contentSha256 = 'abc123' } },
    @{ case = "artifactSha256 kein Hash"; mutate = { param($m) (Get-LibBundle $m).artifactSha256 = 'unused' } },
    @{ case = "Bundle-sha256 kein Hash"; mutate = { param($m) (Get-LibBundle $m).sha256 = 'unused' } },
    @{ case = "applicationArtifact.sha256 kein Hash"; mutate = { param($m) $m.applicationArtifact.sha256 = 'new-app' } },
    @{ case = "Datei-sha256 kein Hash"; mutate = { param($m) (Get-LibFile $m).sha256 = '..\x' } },
    @{ case = "negativer Bundle-Groesse"; mutate = { param($m) (Get-LibBundle $m).size = -1 } },
    @{ case = "gebrochener Dateigroesse"; mutate = { param($m) (Get-LibFile $m).size = 1.5 } },
    @{ case = "Dateigroesse als Text"; mutate = { param($m) (Get-LibFile $m).size = "12" } },
    @{ case = "fehlender Anwendungsgroesse"; mutate = { param($m) $m.applicationArtifact.PSObject.Properties.Remove("size") } },
    @{ case = "unbekannter Bundle-Klasse"; mutate = { param($m) (Get-LibBundle $m).classification = 'evil-dependencies' } },
    @{ case = "fehlendem Bundle"; mutate = { param($m) $m.bundles = @($m.bundles | Where-Object { $_.classification -ne 'third-party-dependencies' }) } },
    @{ case = "assetName mit Pfad"; mutate = { param($m) (Get-LibBundle $m).assetName = '..\evil.zip' } },
    @{ case = "Bundle-fileName ohne zip"; mutate = { param($m) (Get-LibBundle $m).fileName = 'internal.exe' } },
    @{ case = "release mit Pfad"; mutate = { param($m) (Get-LibBundle $m).release = '../store' } },
    @{ case = "applicationArtifact.fileName mit Pfad"; mutate = { param($m) $m.applicationArtifact.fileName = '..\app.jar'; $m.applicationArtifact.path = 'application/..\app.jar' } },
    @{ case = "applicationArtifact.path abweichend"; mutate = { param($m) $m.applicationArtifact.path = 'lib/app.jar' } },
    @{ case = "Dateipfad mit .."; mutate = { param($m) (Get-LibFile $m).path = 'lib/../../_deploy/keep.txt' } },
    @{ case = "Dateipfad mit ."; mutate = { param($m) (Get-LibFile $m).path = 'lib/./dep.jar' } },
    @{ case = "Dateipfad mit Laufwerk"; mutate = { param($m) (Get-LibFile $m).path = 'C:\Windows\evil.jar' } },
    @{ case = "Dateipfad als UNC"; mutate = { param($m) (Get-LibFile $m).path = '\\server\share\lib\evil.jar' } },
    @{ case = "Dateipfad gerootet"; mutate = { param($m) (Get-LibFile $m).path = '\lib\evil.jar' } },
    @{ case = "Dateipfad mit leerem Segment"; mutate = { param($m) (Get-LibFile $m).path = 'lib//dep.jar' } },
    @{ case = "Dateipfad ausserhalb von application und lib"; mutate = { param($m) (Get-LibFile $m).path = 'conf/dep.jar' } },
    @{ case = "Dateiname mit Datenstrom"; mutate = { param($m) (Get-LibFile $m).path = 'lib/dep.jar:evil' } },
    @{ case = "unbekannter Dateiklasse"; mutate = { param($m) (Get-LibFile $m).classification = 'evil-dependencies' } },
    @{ case = "doppeltem Dateipfad in zwei Bundles"; mutate = { param($m) Add-ManifestFile $m 'lib/dep.jar' 'internal-dependencies' } },
    @{ case = "doppeltem Dateipfad im selben Bundle"; mutate = { param($m) Add-ManifestFile $m 'lib/dep.jar' 'third-party-dependencies' } },
    @{ case = "Dateipfad doppelt nur in der Schreibweise"; mutate = { param($m) Add-ManifestFile $m 'lib/DEP.jar' 'internal-dependencies' } },
    @{ case = "Dateipfad doppelt nur im Trenner"; mutate = { param($m) Add-ManifestFile $m 'lib\dep.jar' 'internal-dependencies' } },
    @{ case = "Dateipfad doppelt in Trenner und Schreibweise"; mutate = { param($m) (Get-LibFile $m).path = 'lib\Dep.jar'; Add-ManifestFile $m 'lib/dep.JAR' 'snapshot-dependencies' } },
    @{ case = "doppeltem Anwendungspfad"; mutate = { param($m) Add-ManifestFile $m 'application/app.jar' 'third-party-dependencies' } },
    @{ case = "lib-klassifiziertem Eintrag unter application"; mutate = { param($m) (Get-LibFile $m).path = 'application/dep.jar' } },
    @{ case = "lib-klassifiziertem Eintrag unter application mit Backslash"; mutate = { param($m) (Get-LibFile $m).path = 'application\dep.jar' } },
    @{ case = "Bibliothek der Klasse snapshot unter application"; mutate = { param($m) Add-ManifestFile $m 'application/snapshot.jar' 'snapshot-dependencies' } },
    @{ case = "Anwendungseintrag mit abweichendem Pfad"; mutate = { param($m) (Get-ApplicationFile $m).path = 'application/other.jar' } },
    @{ case = "Anwendungseintrag unter lib"; mutate = { param($m) (Get-ApplicationFile $m).path = 'lib/app.jar' } },
    @{ case = "Anwendungseintrag nur in der Schreibweise abweichend"; mutate = { param($m) (Get-ApplicationFile $m).path = 'application/APP.jar' } },
    @{ case = "Anwendungseintrag nur im Trenner abweichend"; mutate = { param($m) (Get-ApplicationFile $m).path = 'application\app.jar' } },
    @{ case = "fehlendem Anwendungseintrag in files"; mutate = { param($m) Remove-ApplicationFile $m } },
    @{ case = "fehlendem Anwendungseintrag und lib-Eintrag mit Anwendungspfad"; mutate = { param($m) Remove-ApplicationFile $m; Add-ManifestFile $m 'application/app.jar' 'internal-dependencies' } },
    @{ case = "zwei Anwendungseintraegen"; mutate = { param($m) Add-ManifestFile $m 'application/app.jar' 'application' } },
    @{ case = "zwei Anwendungseintraegen mit zweitem Pfad"; mutate = { param($m) Add-ManifestFile $m 'application/other.jar' 'application' } },
    @{ case = "contentSha256 mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.contentSha256 = $b.contentSha256 + "`n" } },
    @{ case = "artifactSha256 mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.artifactSha256 = $b.artifactSha256 + "`n" } },
    @{ case = "Bundle-sha256 mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.sha256 = $b.sha256 + "`n" } },
    @{ case = "applicationArtifact.sha256 mit Zeilenende"; mutate = { param($m) $m.applicationArtifact.sha256 = $m.applicationArtifact.sha256 + "`n" } },
    @{ case = "Datei-sha256 mit Zeilenende"; mutate = { param($m) $f = Get-LibFile $m; $f.sha256 = $f.sha256 + "`n" } },
    @{ case = "assetName mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.assetName = $b.assetName + "`n" } },
    @{ case = "Bundle-fileName mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.fileName = $b.fileName + "`n" } },
    @{ case = "release mit Zeilenende"; mutate = { param($m) $b = Get-LibBundle $m; $b.release = $b.release + "`n" } },
    @{ case = "applicationArtifact.fileName mit Zeilenende"; mutate = { param($m) $m.applicationArtifact.fileName = "app.jar`n"; $m.applicationArtifact.path = "application/app.jar`n" } },
    @{ case = "Dateipfad mit Zeilenende"; mutate = { param($m) $f = Get-LibFile $m; $f.path = $f.path + "`n" } },
    @{ case = "Anwendungsdateipfad mit Zeilenende"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.path = $f.path + "`n" } },
    @{ case = "fehlendem summary"; mutate = { param($m) $m.PSObject.Properties.Remove("summary") } },
    @{ case = "summary ohne Objekt"; mutate = { param($m) $m.summary = 2 } },
    @{ case = "fehlendem summary.fileCount"; mutate = { param($m) $m.summary.PSObject.Properties.Remove("fileCount") } },
    @{ case = "summary.fileCount als Text"; mutate = { param($m) $m.summary.fileCount = "2" } },
    @{ case = "negativem summary.fileCount"; mutate = { param($m) $m.summary.fileCount = -1 } },
    @{ case = "gebrochenem summary.fileCount"; mutate = { param($m) $m.summary.fileCount = 1.5 } },
    @{ case = "summary.fileCount als Wahrheitswert"; mutate = { param($m) $m.summary.fileCount = $true } },
    @{ case = "fehlendem Bundle-fileCount"; mutate = { param($m) (Get-LibBundle $m).PSObject.Properties.Remove("fileCount") } },
    @{ case = "Bundle-fileCount als Text"; mutate = { param($m) (Get-LibBundle $m).fileCount = "1" } },
    @{ case = "negativem Bundle-fileCount"; mutate = { param($m) (Get-LibBundle $m).fileCount = -1 } },
    @{ case = "gebrochenem Bundle-fileCount"; mutate = { param($m) (Get-LibBundle $m).fileCount = 1.5 } },
    @{ case = "zu grossem summary.fileCount"; mutate = { param($m) $m.summary.fileCount = 3 } },
    @{ case = "zu kleinem summary.fileCount"; mutate = { param($m) $m.summary.fileCount = 1 } },
    @{ case = "zu grossem Bundle-fileCount"; mutate = { param($m) (Get-LibBundle $m).fileCount = 2 } },
    @{ case = "zu kleinem Bundle-fileCount"; mutate = { param($m) (Get-LibBundle $m).fileCount = 0 } },
    @{ case = "entferntem lib-Eintrag bei unveraenderten Zaehlern"; mutate = { param($m) Remove-ManifestFile $m 'lib/dep.jar' } },
    @{ case = "zusaetzlichem lib-Eintrag bei unveraenderten Zaehlern"; mutate = { param($m) Add-ManifestFile $m 'lib/extra.jar' 'third-party-dependencies' } },
    @{ case = "fehlender schemaVersion"; mutate = { param($m) $m.PSObject.Properties.Remove("schemaVersion") } },
    @{ case = "schemaVersion null"; mutate = { param($m) $m.schemaVersion = $null } },
    @{ case = "schemaVersion 2"; mutate = { param($m) $m.schemaVersion = 2 } },
    @{ case = "schemaVersion 0"; mutate = { param($m) $m.schemaVersion = 0 } },
    @{ case = "negativer schemaVersion"; mutate = { param($m) $m.schemaVersion = -1 } },
    @{ case = "gebrochener schemaVersion"; mutate = { param($m) $m.schemaVersion = 1.5 } },
    @{ case = "schemaVersion als Text"; mutate = { param($m) $m.schemaVersion = "1" } },
    @{ case = "schemaVersion als Wahrheitswert"; mutate = { param($m) $m.schemaVersion = $true } },
    @{ case = "schemaVersion als Objekt"; mutate = { param($m) $m.schemaVersion = [pscustomobject]@{ value = 1 } } },
    @{ case = "schemaVersion als Liste mit einem Element"; mutate = { param($m) $m.schemaVersion = @(1) } },
    @{ case = "Bundle-fileCount als Liste mit einem Element"; mutate = { param($m) (Get-LibBundle $m).fileCount = @(1) } },
    @{ case = "summary.fileCount als Liste mit einem Element"; mutate = { param($m) $m.summary.fileCount = @(2) } },
    @{ case = "Bundle-size als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.size = @($b.size) } },
    @{ case = "Dateigroesse als Liste mit einem Element"; mutate = { param($m) $f = Get-LibFile $m; $f.size = @($f.size) } },
    @{ case = "Anwendungseintrag-Groesse als Liste mit einem Element"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.size = @($f.size) } },
    @{ case = "applicationArtifact.size als Liste mit einem Element"; mutate = { param($m) $m.applicationArtifact.size = @($m.applicationArtifact.size) } },
    @{ case = "applicationArtifact.fileName als Liste mit einem Element"; mutate = { param($m) $m.applicationArtifact.fileName = @($m.applicationArtifact.fileName) } },
    @{ case = "applicationArtifact.path als Liste mit einem Element"; mutate = { param($m) $m.applicationArtifact.path = @($m.applicationArtifact.path) } },
    @{ case = "applicationArtifact.sha256 als Liste mit einem Element"; mutate = { param($m) $m.applicationArtifact.sha256 = @($m.applicationArtifact.sha256) } },
    @{ case = "Bundle-classification als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.classification = @($b.classification) } },
    @{ case = "contentSha256 als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.contentSha256 = @($b.contentSha256) } },
    @{ case = "artifactSha256 als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.artifactSha256 = @($b.artifactSha256) } },
    @{ case = "Bundle-sha256 als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.sha256 = @($b.sha256) } },
    @{ case = "assetName als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.assetName = @($b.assetName) } },
    @{ case = "Bundle-fileName als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.fileName = @($b.fileName) } },
    @{ case = "release als Liste mit einem Element"; mutate = { param($m) $b = Get-LibBundle $m; $b.release = @($b.release) } },
    @{ case = "Dateipfad als Liste mit einem Element"; mutate = { param($m) $f = Get-LibFile $m; $f.path = @($f.path) } },
    @{ case = "Dateiklasse als Liste mit einem Element"; mutate = { param($m) $f = Get-LibFile $m; $f.classification = @($f.classification) } },
    @{ case = "Datei-sha256 als Liste mit einem Element"; mutate = { param($m) $f = Get-LibFile $m; $f.sha256 = @($f.sha256) } },
    @{ case = "Anwendungseintrag-Pfad als Liste mit einem Element"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.path = @($f.path) } },
    @{ case = "Anwendungseintrag-Klasse als Liste mit einem Element"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.classification = @($f.classification) } },
    @{ case = "Anwendungseintrag-sha256 als Liste mit einem Element"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.sha256 = @($f.sha256) } },
    @{ case = "Anwendungseintrag mit anderem sha256"; mutate = { param($m) (Get-ApplicationFile $m).sha256 = (Get-LabelSha256 "other-application") } },
    @{ case = "applicationArtifact.sha256 geaendert, Anwendungseintrag nicht"; mutate = { param($m) $m.applicationArtifact.sha256 = (Get-LabelSha256 "other-application") } },
    @{ case = "Anwendungseintrag mit groesserer Groesse"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.size = $f.size + 1 } },
    @{ case = "Anwendungseintrag mit Groesse 0"; mutate = { param($m) (Get-ApplicationFile $m).size = 0 } },
    @{ case = "applicationArtifact.size geaendert, Anwendungseintrag nicht"; mutate = { param($m) $m.applicationArtifact.size = $m.applicationArtifact.size + 1 } },
    @{ case = "null-Eintrag in files neben gueltigen Eintraegen"; mutate = { param($m) $m.files = @($m.files[0], $null, $m.files[1]) } },
    @{ case = "null-Eintrag am Ende von files"; mutate = { param($m) $m.files = @($m.files[0], $m.files[1], $null) } },
    @{ case = "files null"; mutate = { param($m) $m.files = $null } },
    @{ case = "fehlendem files"; mutate = { param($m) $m.PSObject.Properties.Remove("files") } },
    @{ case = "files mit nur einem null-Eintrag"; mutate = { param($m) $m.files = @($null) } },
    @{ case = "leerem files"; mutate = { param($m) $m.files = @() } },
    @{ case = "Text als Eintrag in files"; mutate = { param($m) $m.files = @($m.files[0], "lib/dep.jar", $m.files[1]) } }
  ) {
    $fixture = New-ValidationFixture ("invalid-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig"
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    # Nur das Manifest selbst wurde geladen; kein Bundle, keine Anwendung
    $ghLines = @(Get-GhLogLines $fixture.GhLog)
    $ghLines.Count | Should -Be 1
    $ghLines[0] | Should -Match "--pattern deployment-manifest.json"
    # Kein Stop, kein Loeschen; Cache, Staging und Releases wurden nie angelegt
    ($global:UpdaterCalls -join ",") | Should -Be ""
    foreach ($folder in @("cache", "_staging", "releases")) {
      Test-Path -LiteralPath (Join-Path $fixture.Root $folder) | Should -Be $false
    }
    Test-Path -LiteralPath (Join-Path $fixture.Victim "keep.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
  }

  It "names the duplicate file path and the rule when two bundles share a path" {
    $fixture = New-ValidationFixture "duplicate-named" { param($m) Add-ManifestFile $m 'lib/Dep.jar' 'internal-dependencies' }

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig: files\[\]\.path \(doppelt\) 'lib/Dep\.jar'"
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "names the rule when a library entry sits under application/ (<case>)" -ForEach @(
    @{ case = "Klasse third-party"; mutate = { param($m) (Get-LibFile $m).path = 'application/dep.jar' }; expected = "Manifest ungueltig: files\[\]\.path \(Bibliothek der Klasse third-party-dependencies nur unter lib/\) 'application/dep\.jar'" },
    @{ case = "Klasse internal"; mutate = { param($m) Add-ManifestFile $m 'application/internal.jar' 'internal-dependencies' }; expected = "Manifest ungueltig: files\[\]\.path \(Bibliothek der Klasse internal-dependencies nur unter lib/\) 'application/internal\.jar'" }
  ) {
    $fixture = New-ValidationFixture ("rule-lib-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match $expected
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "names the rule when the application entry deviates from applicationArtifact.path" {
    $fixture = New-ValidationFixture "rule-application-path" { param($m) (Get-ApplicationFile $m).path = 'application/other.jar' }

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig: files\[\]\.path \(Anwendung nur als applicationArtifact\.path 'application/app\.jar'\) 'application/other\.jar'"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "catches an application path in a library entry through the seeded duplicate set even without an application entry" {
    $fixture = New-ValidationFixture "rule-seed" {
      param($m)
      Remove-ApplicationFile $m
      Add-ManifestFile $m 'application/app.jar' 'internal-dependencies'
    }

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig: files\[\]\.path \(doppelt\) 'application/app\.jar'"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "requires exactly one application entry in files (<case>)" -ForEach @(
    @{ case = "none"; mutate = { param($m) Remove-ApplicationFile $m }; found = 0 },
    @{ case = "two"; mutate = { param($m) Add-ManifestFile $m 'application/app.jar' 'application' }; found = 2 }
  ) {
    $fixture = New-ValidationFixture ("rule-exactly-one-" + $case) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig: files\[\]\.classification \(genau ein Eintrag application erwartet\) 'gefunden: $found'"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  # Ein null-Eintrag in files[] wird abgewiesen, nicht uebersprungen; fehlendes oder null-wertiges files ist Pflichtfehler.
  # Ein leeres files[] bleibt bei der bisherigen Pruefung (kein Anwendungseintrag).
  It "names the rule when files[] is not a usable list of objects (<case>)" -ForEach @(
    @{ case = "null entry next to valid entries"; mutate = { param($m) $m.files = @($m.files[0], $null, $m.files[1]) }; expected = "Manifest ungueltig: files\[\] 'kein Objekt'" },
    @{ case = "null entry at the end"; mutate = { param($m) $m.files = @($m.files[0], $m.files[1], $null) }; expected = "Manifest ungueltig: files\[\] 'kein Objekt'" },
    @{ case = "only a null entry"; mutate = { param($m) $m.files = @($null) }; expected = "Manifest ungueltig: files\[\] 'kein Objekt'" },
    @{ case = "text entry"; mutate = { param($m) $m.files = @($m.files[0], "lib/dep.jar", $m.files[1]) }; expected = "Manifest ungueltig: files\[\] 'kein Objekt'" },
    @{ case = "files is null"; mutate = { param($m) $m.files = $null }; expected = "Manifest ungueltig: files 'fehlt'" },
    @{ case = "files is missing"; mutate = { param($m) $m.PSObject.Properties.Remove("files") }; expected = "Manifest ungueltig: files 'fehlt'" },
    @{ case = "files is an empty list"; mutate = { param($m) $m.files = @() }; expected = "Manifest ungueltig: files\[\]\.classification \(genau ein Eintrag application erwartet\) 'gefunden: 0'" }
  ) {
    $fixture = New-ValidationFixture ("rule-files-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match $expected
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "names the counter and the files[] count when a file count does not match files[] (<case>)" -ForEach @(
    @{ case = "Bundle-fileCount zu gross"; mutate = { param($m) (Get-LibBundle $m).fileCount = 2 }; expected = "Manifest ungueltig: third-party-dependencies\.fileCount \(files\[\] enthaelt 1\) '2'" },
    @{ case = "Bundle-fileCount zu klein"; mutate = { param($m) (Get-LibBundle $m).fileCount = 0 }; expected = "Manifest ungueltig: third-party-dependencies\.fileCount \(files\[\] enthaelt 1\) '0'" },
    @{ case = "lib-Eintrag entfernt"; mutate = { param($m) Remove-ManifestFile $m 'lib/dep.jar' }; expected = "Manifest ungueltig: third-party-dependencies\.fileCount \(files\[\] enthaelt 0\) '1'" },
    @{ case = "Gesamtzaehler zu gross bei stimmigen Bundle-Zaehlern"; mutate = { param($m) $m.summary.fileCount = 3 }; expected = "Manifest ungueltig: summary\.fileCount \(files\[\] enthaelt 2\) '3'" },
    @{ case = "Gesamtzaehler zu klein bei stimmigen Bundle-Zaehlern"; mutate = { param($m) $m.summary.fileCount = 1 }; expected = "Manifest ungueltig: summary\.fileCount \(files\[\] enthaelt 2\) '1'" }
  ) {
    $fixture = New-ValidationFixture ("rule-count-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match $expected
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "names the rule when <case>" -ForEach @(
    @{ case = "schemaVersion is 2"; mutate = { param($m) $m.schemaVersion = 2 }; expected = "Manifest ungueltig: schemaVersion \(erwartet 1\) '2'" },
    @{ case = "schemaVersion is missing"; mutate = { param($m) $m.PSObject.Properties.Remove("schemaVersion") }; expected = "Manifest ungueltig: schemaVersion \(erwartet 1\) ''" },
    @{ case = "the application entry deviates in sha256"; mutate = { param($m) (Get-ApplicationFile $m).sha256 = (Get-LabelSha256 "other-application") }; expected = "Manifest ungueltig: files\[\]\.sha256 \(Anwendung, abweichend von applicationArtifact\.sha256\) '[0-9a-f]{64}'" },
    @{ case = "the application entry deviates in size"; mutate = { param($m) (Get-ApplicationFile $m).size = 0 }; expected = "Manifest ungueltig: files\[\]\.size \(Anwendung, abweichend von applicationArtifact\.size\) '0'" }
  ) {
    $fixture = New-ValidationFixture ("rule-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match $expected
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "rejects <case> in a dry run too" -ForEach @(
    @{ case = "schemaVersion 2"; mutate = { param($m) $m.schemaVersion = 2 } },
    @{ case = "an application entry with another sha256"; mutate = { param($m) (Get-ApplicationFile $m).sha256 = (Get-LabelSha256 "other-application") } },
    @{ case = "an application entry with another size"; mutate = { param($m) $f = Get-ApplicationFile $m; $f.size = $f.size + 1 } }
  ) {
    $fixture = New-ValidationFixture ("dry-" + (Get-LabelSha256 $case).Substring(0, 12)) $mutate

    $result = Invoke-ValidationUpdater $fixture -DryRun

    $result.Failure | Should -Match "Manifest ungueltig"
    $result.Output | Should -Not -Match "Remote manifest:"
    Test-Path -LiteralPath (Join-Path $fixture.Root "cache") | Should -Be $false
  }

  It "rejects an invalid manifest in a dry run too" {
    $fixture = New-ValidationFixture "invalid-dry-run" { param($m) (Get-LibBundle $m).contentSha256 = '..\..\_deploy' }

    $result = Invoke-ValidationUpdater $fixture -DryRun

    $result.Failure | Should -Match "Manifest ungueltig"
    $result.Output | Should -Not -Match "Remote manifest:"
    Test-Path -LiteralPath (Join-Path $fixture.Root "cache") | Should -Be $false
  }

  It "still deploys a valid manifest with forward-slash and backslash file paths" {
    $fixture = New-ValidationFixture "valid" { param($m) (Get-LibFile $m).path = 'lib\dep.jar' } -WithCache

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -BeNullOrEmpty
    $result.Output | Should -Match "DEPLOY SUCCESS"
    ($global:UpdaterCalls -join ",") | Should -Be "Stop svc,Start svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\lib\dep.jar") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Victim "keep.txt") -PathType Leaf | Should -Be $true
  }

  It "verifies the staged release once more before the stop and rejects an extra file in staged lib" {
    $fixture = New-ValidationFixture "stage-extra" -WithCache
    # Die Attrappe legt nach dem Kopieren des Manifests eine fremde Datei in lib des Stagings ab
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        Set-Content -LiteralPath (Join-Path (Split-Path -Parent $Destination) "lib\extra.jar") -Value "extra" -Encoding ASCII
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging"
    $result.Failure | Should -Match "extra\.jar"
    $result.Failure | Should -Match "Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    # Weder gestoppt noch getauscht: der alte Stand bleibt unberuehrt
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\lib") | Should -Be $false
  }

  It "verifies the staged release once more before the stop and rejects an extra file in staged application" {
    $fixture = New-ValidationFixture "stage-extra-application" -WithCache
    # Die Attrappe legt nach dem Kopieren des Manifests eine fremde Datei in application des Stagings ab
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        Set-Content -LiteralPath (Join-Path (Split-Path -Parent $Destination) "application\extra.jar") -Value "extra" -Encoding ASCII
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging"
    $result.Failure | Should -Match "application/extra\.jar"
    $result.Failure | Should -Match "Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\application") | Should -Be $false
  }

  It "verifies the staged release once more before the stop and rejects an extra file in the staging root" {
    $fixture = New-ValidationFixture "stage-extra-root" -WithCache
    # Die Attrappe legt nach dem Kopieren des Manifests eine fremde Datei neben das Manifest in den Wurzelordner des Stagings
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        Set-Content -LiteralPath (Join-Path (Split-Path -Parent $Destination) "application.yml") -Value "extra" -Encoding ASCII
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging: Wurzelordner enthaelt Dateien ausserhalb des Manifests: application\.yml"
    $result.Failure | Should -Match "Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\application.yml") | Should -Be $false
  }

  It "verifies the staged release once more before the stop and rejects a foreign folder with files in the staging root" {
    $fixture = New-ValidationFixture "stage-extra-root-folder" -WithCache
    # Die Attrappe legt nach dem Kopieren des Manifests einen fremden Ordner mit Datei (config\application.yml) in den Wurzelordner des Stagings
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        $configFolder = Join-Path (Split-Path -Parent $Destination) "config"
        New-Item -ItemType Directory -Force -Path $configFolder | Out-Null
        Set-Content -LiteralPath (Join-Path $configFolder "application.yml") -Value "extra" -Encoding ASCII
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging: Wurzelordner enthaelt Dateien ausserhalb des Manifests: config/ - Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    # Weder gestoppt noch getauscht: der alte Stand bleibt unberuehrt, config kommt nicht nach current
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\config") | Should -Be $false
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\application") | Should -Be $false
  }

  It "verifies the staged release once more before the stop and rejects a missing manifest file in the staging" {
    $fixture = New-ValidationFixture "stage-manifest-missing" -WithCache
    # Die Attrappe entfernt das Manifest direkt nach dem Kopieren wieder aus dem Staging
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        Microsoft.PowerShell.Management\Remove-Item -LiteralPath $Destination -Force
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging: deployment-manifest\.json fehlt im Staging - Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    # Weder gestoppt noch getauscht: der alte Stand bleibt unberuehrt
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\lib") | Should -Be $false
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\deployment-manifest.json") | Should -Be $false
  }

  It "verifies the staged release once more before the stop and rejects a damaged manifest file in the staging" {
    $fixture = New-ValidationFixture "stage-manifest-damaged" -WithCache
    # Die Attrappe ueberschreibt das Manifest direkt nach dem Kopieren im Staging mit einem leeren Objekt
    function global:Copy-Item {
      param([string]$LiteralPath, [string]$Destination, [switch]$Force)
      Microsoft.PowerShell.Management\Copy-Item -LiteralPath $LiteralPath -Destination $Destination -Force:$Force
      if ($Destination -like "*_staging*deployment-manifest.json") {
        [System.IO.File]::WriteAllText($Destination, "{}")
      }
    }
    try {
      $result = Invoke-ValidationUpdater $fixture
    } finally {
      Microsoft.PowerShell.Management\Remove-Item Function:\Copy-Item -Force -ErrorAction SilentlyContinue
    }

    $result.Failure | Should -Match "Abschlusspruefung Staging: deployment-manifest\.json weicht vom geprueften Manifest ab - Abbruch vor dem Stop"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    ($global:UpdaterCalls -join ",") | Should -Not -Match "Stop svc"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\lib") | Should -Be $false
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\deployment-manifest.json") | Should -Be $false
  }

  # ConvertTo-Json schreibt 2.0 oder 2e0 nicht zurueck; der Fall ersetzt die Zahl deshalb im Manifesttext der gh-Attrappe
  It "rejects a counter written as <literal> in the manifest text" -ForEach @(
    @{ literal = "2.0" },
    @{ literal = "2e0" },
    @{ literal = "2E0" }
  ) {
    $fixture = New-ValidationFixture ("rule-integer-" + (Get-LabelSha256 $literal).Substring(0, 12))
    $stored = Join-Path $fixture.Store "deployment-manifest.json"
    $text = Get-Content -Raw -LiteralPath $stored
    $pattern = '("fileCount":\s*)2(\s*[,}\r\n])'
    @([regex]::Matches($text, $pattern)).Count | Should -Be 1
    [regex]::Replace($text, $pattern, '${1}' + $literal + '${2}') | Set-Content -LiteralPath $stored -Encoding UTF8 -NoNewline

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -Match "Manifest ungueltig: summary\.fileCount"
    $result.Failure | Should -Match "Abbruch vor jedem Download, jedem Loeschen und jedem Stop"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 1
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "keeps a guard file outside the cache when contentSha256 points there" {
    # Mit vollstaendigem Cache erreichte ein ungeprueftes Manifest das rekursive Loeschen von _deploy
    $fixture = New-ValidationFixture "victim" { param($m) (Get-LibBundle $m).contentSha256 = '..\..\_deploy' } -WithCache

    $result = Invoke-ValidationUpdater $fixture

    Test-Path -LiteralPath (Join-Path $fixture.Victim "keep.txt") -PathType Leaf | Should -Be $true
    $result.Failure | Should -Match "Manifest ungueltig: third-party-dependencies\.contentSha256"
    ($global:UpdaterCalls -join ",") | Should -Be ""
  }

  It "still refreshes a stale cache directory below the cache root" {
    $fixture = New-ValidationFixture "refresh" {
      param($m)
      $source = Join-Path $TestDrive "refresh-src\lib"
      New-Item -ItemType Directory -Force -Path $source | Out-Null
      Set-Content -LiteralPath (Join-Path $source "dep.jar") -Value "third-party dependency" -Encoding ASCII
      $zip = Join-Path $TestDrive "third.zip"
      Compress-Archive -Path (Join-Path $TestDrive "refresh-src\*") -DestinationPath $zip
      $bundle = Get-LibBundle $m
      $bundle.sha256 = Get-TestSha256 $zip
      $bundle.artifactSha256 = Get-TestSha256 $zip
      $bundle.size = (Get-Item -LiteralPath $zip).Length
      $bundle.release = "tag-1"
    } -WithCache
    Copy-Item -LiteralPath (Join-Path $TestDrive "third.zip") -Destination $fixture.Store
    $cachedFile = Join-Path $fixture.Root ("cache\" + (Get-LabelSha256 "v-third") + "\lib\dep.jar")
    Set-Content -LiteralPath $cachedFile -Value "stale content" -Encoding ASCII

    $result = Invoke-ValidationUpdater $fixture

    $result.Failure | Should -BeNullOrEmpty
    $result.Output | Should -Match "DEPLOY SUCCESS"
    Get-Content -Raw -LiteralPath $cachedFile | Should -Match "third-party dependency"
    ($global:UpdaterCalls -join ",") | Should -Match ("Remove [^,]*" + (Get-LabelSha256 "v-third"))
  }

  It "refuses a second run while the run lock is held (DryRun=<dryRun>) and runs after release" -ForEach @(@{ dryRun = $true }, @{ dryRun = $false }) {
    $fixture = New-ValidationFixture "lock-$dryRun" -WithCache
    # Ein anderer Lauf haelt die Sperre: exklusives Handle auf <Dienstordner>\.deploy.lock
    $handle = [System.IO.File]::Open($fixture.Lock, [System.IO.FileMode]::OpenOrCreate, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    try {
      $blocked = Invoke-ValidationUpdater $fixture -DryRun:$dryRun
    } finally {
      $handle.Dispose()
    }

    $blocked.Failure | Should -Match "Laufsperre"
    $blocked.Failure | Should -Match ([regex]::Escape($fixture.Lock))
    $blocked.Failure | Should -Match "ein anderer Updater-Lauf fuer diesen Dienst ist aktiv, Abbruch vor jeder Aenderung"
    @(Get-GhLogLines $fixture.GhLog).Count | Should -Be 0
    ($global:UpdaterCalls -join ",") | Should -Be ""
    Test-Path -LiteralPath (Join-Path $fixture.Root "_downloads") | Should -Be $false

    $released = Invoke-ValidationUpdater $fixture -DryRun:$dryRun

    $released.Failure | Should -BeNullOrEmpty
    if ($dryRun) {
      $released.Output | Should -Match "Remote manifest:"
    } else {
      $released.Output | Should -Match "DEPLOY SUCCESS"
    }
  }

  It "releases the run lock after success and after failure and keeps it out of current" {
    $fixture = New-ValidationFixture "lock-release" -WithCache

    $success = Invoke-ValidationUpdater $fixture
    $success.Output | Should -Match "DEPLOY SUCCESS"
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\.deploy.lock") | Should -Be $false
    $handle = [System.IO.File]::Open($fixture.Lock, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $handle.Dispose()

    $invalid = New-ValidationFixture "lock-release" { param($m) (Get-LibBundle $m).contentSha256 = 'bad' }
    $failure = Invoke-ValidationUpdater $invalid
    $failure.Failure | Should -Match "Manifest ungueltig"
    $handle = [System.IO.File]::Open($fixture.Lock, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $handle.Dispose()
  }
}

Describe "incremental updater final staging verification" {
  BeforeAll {
    # Die Abschlusspruefung samt der Hash-Helfer wird per AST aus dem Updater gelesen und je Test eingebunden
    $script:StagedCheckFunctions = @(
      "Get-Sha256", "Sort-Ordinal", "Add-ContentText", "Add-ContentStream", "Add-NormalizedManifestContent",
      "Get-JarContentSha256", "Get-DeploymentSha256", "Assert-StagedReleaseComplete"
    )
    $found = Get-UpdaterFunctions $script:StagedCheckFunctions
    $script:StagedCheckSource = ($found | ForEach-Object { $_.Extent.Text }) -join "`n"
    $script:StagedCheckFound = @($found | ForEach-Object { $_.Name })

    function New-ManifestFileEntry([string]$Path, [string]$Classification, [string]$FullPath, [string]$Sha256) {
      [pscustomobject]@{ path = $Path; fileName = (Split-Path -Leaf $FullPath); classification = $Classification; sha256 = $Sha256; size = (Get-Item -LiteralPath $FullPath).Length }
    }

    # Staging mit application\app.jar, lib\a.jar (Drittanbieter) und lib\b.jar (Drittanbieter, Pfad mit Backslash im Manifest)
    function New-StagedFixture([string]$Name) {
      $staging = Join-Path $TestDrive $Name
      New-Item -ItemType Directory -Force -Path (Join-Path $staging "application"), (Join-Path $staging "lib") | Out-Null
      $app = Join-Path $staging "application\app.jar"
      $libA = Join-Path $staging "lib\a.jar"
      $libB = Join-Path $staging "lib\b.jar"
      Set-Content -LiteralPath $app -Value "application" -Encoding ASCII
      Set-Content -LiteralPath $libA -Value "library a" -Encoding ASCII
      Set-Content -LiteralPath $libB -Value "library b" -Encoding ASCII
      $appEntry = New-ManifestFileEntry "application/app.jar" "application" $app (Get-TestSha256 $app)
      $manifest = [pscustomobject]@{
        applicationArtifact = [pscustomobject]@{ path = "application/app.jar"; fileName = "app.jar"; sha256 = $appEntry.sha256; size = $appEntry.size }
        files = @(
          $appEntry,
          (New-ManifestFileEntry "lib/a.jar" "third-party-dependencies" $libA (Get-TestSha256 $libA)),
          (New-ManifestFileEntry "lib\b.jar" "third-party-dependencies" $libB (Get-TestSha256 $libB))
        )
      }
      # Das gestagte Manifest ist die Kopie des geprueften Manifests; ManifestSha256 ist der Hash der Quelle beim Lesen
      $stagedManifest = Join-Path $staging "deployment-manifest.json"
      $manifest | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $stagedManifest -Encoding ASCII
      @{ Staging = $staging; Manifest = $manifest; App = $app; LibA = $libA; LibB = $libB; StagedManifest = $stagedManifest; ManifestSha256 = (Get-TestSha256 $stagedManifest) }
    }
  }

  It "finds the verification function in the updater" {
    $script:StagedCheckFound | Should -Contain "Assert-StagedReleaseComplete"
  }

  It "accepts a staging that matches the manifest exactly" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-ok"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Not -Throw
  }

  It "rejects a staged library with changed content of the same size" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-sha"
    Set-Content -LiteralPath $fixture.LibA -Value "library X" -Encoding ASCII

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*lib/a.jar*"
  }

  It "rejects a staged library with a different size" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-size"
    Set-Content -LiteralPath $fixture.LibB -Value "library b but longer" -Encoding ASCII

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*b.jar*Groesse*"
  }

  It "rejects a changed staged application artifact" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-app"
    Set-Content -LiteralPath $fixture.App -Value "application!" -Encoding ASCII

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*app.jar*"
  }

  It "rejects a missing staged library" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-missing"
    Remove-Item -LiteralPath $fixture.LibA

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*lib/a.jar*fehlt*"
  }

  It "rejects an extra file in the staged lib folder, also in a subfolder" -ForEach @(
    @{ extra = "extra.jar" },
    @{ extra = "sub\extra.jar" }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-extra-" + (Get-LabelSha256 $extra).Substring(0, 8))
    $extraPath = Join-Path $fixture.Staging ("lib\" + $extra)
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extraPath) | Out-Null
    Set-Content -LiteralPath $extraPath -Value "not in manifest" -Encoding ASCII

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*extra.jar*"
  }

  It "rejects an extra file in the staged application folder (<extra>)" -ForEach @(
    @{ extra = "extra.jar" },
    @{ extra = "sub\extra.jar" },
    @{ extra = "app.jar.bak" },
    @{ extra = "lib\a.jar" }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-app-extra-" + (Get-LabelSha256 $extra).Substring(0, 8))
    $extraPath = Join-Path $fixture.Staging ("application\" + $extra)
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $extraPath) | Out-Null
    Set-Content -LiteralPath $extraPath -Value "not in manifest" -Encoding ASCII
    $expected = "*application/" + $extra.Replace('\', '/') + "*"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw $expected
  }

  # Im Wurzelordner legt der Updater neben application\ und lib\ nur deployment-manifest.json ab; die Datei muss
  # vorhanden sein und dem Manifest entsprechen, das gelesen und geprueft wurde (SHA-256 der Quelle)
  It "rejects a staging without the manifest file" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-manifest-missing"
    Remove-Item -LiteralPath $fixture.StagedManifest

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Abschlusspruefung Staging: deployment-manifest.json fehlt im Staging - Abbruch vor dem Stop.*"
  }

  It "rejects a staged manifest file that differs from the checked manifest (<case>)" -ForEach @(
    @{ case = "leeres Objekt"; mutate = { param($path) [System.IO.File]::WriteAllText($path, "{}") } },
    @{ case = "leere Datei"; mutate = { param($path) [System.IO.File]::WriteAllBytes($path, [byte[]]@()) } },
    @{ case = "abgeschnitten"; mutate = { param($path) $text = [System.IO.File]::ReadAllText($path); [System.IO.File]::WriteAllText($path, $text.Substring(0, [int]($text.Length / 2))) } },
    @{ case = "ein Zeichen angehaengt"; mutate = { param($path) [System.IO.File]::AppendAllText($path, " ") } }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-root-manifest-changed-" + (Get-LabelSha256 $case).Substring(0, 8))
    & $mutate $fixture.StagedManifest

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Abschlusspruefung Staging: deployment-manifest.json weicht vom geprueften Manifest ab - Abbruch vor dem Stop.*"
  }

  It "rejects a staged manifest file when the checked manifest has another hash" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-manifest-other-hash"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging (Get-LabelSha256 "other manifest") } | Should -Throw "*deployment-manifest.json weicht vom geprueften Manifest ab - Abbruch vor dem Stop.*"
  }

  It "rejects an extra file in the staging root (<extra>)" -ForEach @(
    @{ extra = "application.yml" },
    @{ extra = "extra.jar" },
    @{ extra = "deployment-manifest.json.bak" },
    @{ extra = ".env" }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-root-extra-" + (Get-LabelSha256 $extra).Substring(0, 8))
    Set-Content -LiteralPath (Join-Path $fixture.Staging $extra) -Value "not in manifest" -Encoding ASCII
    $expected = "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: " + $extra + " - Abbruch vor dem Stop.*"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw $expected
  }

  It "rejects an extra folder in the staging root (<extra>)" -ForEach @(
    @{ extra = "config"; withFile = $true; hidden = $false },
    @{ extra = "empty-folder"; withFile = $false; hidden = $false },
    @{ extra = ".hidden-folder"; withFile = $false; hidden = $true },
    @{ extra = "hidden-config"; withFile = $true; hidden = $true }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-root-folder-" + (Get-LabelSha256 $extra).Substring(0, 8))
    $extraFolder = Join-Path $fixture.Staging $extra
    New-Item -ItemType Directory -Force -Path $extraFolder | Out-Null
    if ($withFile) {
      Set-Content -LiteralPath (Join-Path $extraFolder "application.yml") -Value "not in manifest" -Encoding ASCII
    }
    if ($hidden) {
      $item = Get-Item -LiteralPath $extraFolder -Force
      $item.Attributes = $item.Attributes -bor [System.IO.FileAttributes]::Hidden
    }
    $expected = "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: " + $extra + "/ - Abbruch vor dem Stop.*"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw $expected
  }

  It "rejects a hidden file in the staging root" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-hidden-file"
    $hiddenFile = Join-Path $fixture.Staging "secret.yml"
    Set-Content -LiteralPath $hiddenFile -Value "not in manifest" -Encoding ASCII
    $item = Get-Item -LiteralPath $hiddenFile -Force
    $item.Attributes = $item.Attributes -bor [System.IO.FileAttributes]::Hidden

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: secret.yml - Abbruch vor dem Stop.*"
  }

  It "rejects a folder named like the manifest file in the staging root" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-manifest-folder"
    Remove-Item -LiteralPath $fixture.StagedManifest
    New-Item -ItemType Directory -Force -Path $fixture.StagedManifest | Out-Null

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: deployment-manifest.json/ - Abbruch vor dem Stop.*"
  }

  It "rejects a file named lib instead of the lib folder in the staging root" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-lib-file"
    # Manifest nur mit der Anwendung: ohne Bibliotheksdateien faellt das fehlende lib-Verzeichnis nicht schon bei den Dateipruefungen auf
    $fixture.Manifest.files = @($fixture.Manifest.files | Where-Object { $_.classification -eq "application" })
    Remove-Item -LiteralPath (Join-Path $fixture.Staging "lib") -Recurse -Force
    Set-Content -LiteralPath (Join-Path $fixture.Staging "lib") -Value "not a folder" -Encoding ASCII

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: lib - Abbruch vor dem Stop.*"
  }

  # Namen im Wurzelordner werden exakt verglichen (-ccontains); -contains ignorierte die Schreibweise.
  # Auf dem Standard-NTFS (ohne Unterscheidung der Schreibweise) ist ein Application\ neben application\ nicht
  # herstellbar. Der Fall "statt" laeuft deshalb mit einem echten Ordner, der von application in Application
  # umbenannt wird, der Fall "neben" sowie Datei und lib mit einer Auflistung, der gemockte Eintraege angehaengt werden.
  It "rejects the application folder written as Application instead of application" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-case-renamed"
    Rename-Item -LiteralPath (Join-Path $fixture.Staging "application") -NewName "application-tmp"
    Rename-Item -LiteralPath (Join-Path $fixture.Staging "application-tmp") -NewName "Application"
    @(Get-ChildItem -LiteralPath $fixture.Staging -Force | ForEach-Object { $_.Name } | Sort-Object) | Should -Contain "Application"

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw "*Wurzelordner enthaelt Dateien ausserhalb des Manifests: Application/ - Abbruch vor dem Stop.*"
  }

  It "rejects an entry in the staging root that differs only in case (mocked listing: <extra>)" -ForEach @(
    @{ extra = "Application"; container = $true; expected = "Application/" },
    @{ extra = "LIB"; container = $true; expected = "LIB/" },
    @{ extra = "Deployment-Manifest.json"; container = $false; expected = "Deployment-Manifest.json" }
  ) {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture ("final-root-case-" + (Get-LabelSha256 $extra).Substring(0, 8))
    $script:CaseStagingRoot = $fixture.Staging
    $script:CaseEntries = @([pscustomobject]@{ Name = $extra; PSIsContainer = $container })
    # Die echte Auflistung des Wurzelordners plus der Eintrag, der nur in der Schreibweise abweicht
    function Get-ChildItem {
      param([string]$LiteralPath, [switch]$Recurse, [switch]$Force)
      $real = @(Microsoft.PowerShell.Management\Get-ChildItem @PSBoundParameters)
      if ($LiteralPath -eq $script:CaseStagingRoot -and -not $Recurse) { return @($real + $script:CaseEntries) }
      return $real
    }

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Throw ("*Wurzelordner enthaelt Dateien ausserhalb des Manifests: " + $expected + " - Abbruch vor dem Stop.*")
  }

  It "accepts the application and lib folders together with the manifest file in the staging root" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-root-expected-entries"

    @(Get-ChildItem -LiteralPath $fixture.Staging -Force | ForEach-Object { $_.Name } | Sort-Object) -join "," | Should -Be "application,deployment-manifest.json,lib"
    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Not -Throw
  }

  It "compares a snapshot jar by its content hash, not by the raw file hash" {
    . ([scriptblock]::Create($script:StagedCheckSource))
    $fixture = New-StagedFixture "final-snapshot"
    $source = Join-Path $TestDrive "final-snapshot-src"
    New-Item -ItemType Directory -Force -Path (Join-Path $source "META-INF") | Out-Null
    Set-Content -LiteralPath (Join-Path $source "META-INF\MANIFEST.MF") -Value "Manifest-Version: 1.0`nCreated-By: Pester" -Encoding ASCII
    Set-Content -LiteralPath (Join-Path $source "payload.txt") -Value "snapshot library" -Encoding ASCII
    $first = Join-Path $TestDrive "final-snapshot-1.jar"
    Compress-Archive -Path (Join-Path $source "*") -DestinationPath ($first + ".zip")
    Move-Item -LiteralPath ($first + ".zip") -Destination $first
    $expected = Get-DeploymentSha256 $first "snapshot-dependencies"
    # Gleicher Inhalt, andere Zeitstempel im Archiv: die Rohdatei unterscheidet sich, der Inhaltshash nicht
    (Get-Item -LiteralPath (Join-Path $source "payload.txt")).LastWriteTime = (Get-Date).AddDays(-3)
    $second = Join-Path $TestDrive "final-snapshot-2.jar"
    Compress-Archive -Path (Join-Path $source "*") -DestinationPath ($second + ".zip")
    Move-Item -LiteralPath ($second + ".zip") -Destination $second
    (Get-Sha256 $second) | Should -Not -Be (Get-Sha256 $first)
    $expected | Should -Be (Get-DeploymentSha256 $second "snapshot-dependencies")
    $staged = Join-Path $fixture.Staging "lib\snap.jar"
    Copy-Item -LiteralPath $second -Destination $staged
    $fixture.Manifest.files = @($fixture.Manifest.files) + (New-ManifestFileEntry "lib/snap.jar" "snapshot-dependencies" $staged $expected)

    { Assert-StagedReleaseComplete $fixture.Manifest $fixture.Staging $fixture.ManifestSha256 } | Should -Not -Throw
  }
}

# Groessen und Zaehler nimmt der Updater nur als ganze JSON-Zahl ohne Bruch- und Exponentteil (wie Jackson ein long
# schreibt). Windows PowerShell 5.1 liefert mit ConvertFrom-Json: 100 -> Int32, 9999999999 -> Int64, 100.0 -> Decimal
# ("100.0"), 1e2 -> Double (100), 99999999999999999999 -> Decimal ohne Nachkommastellen. Entscheidung: angenommen
# werden nur Int32 und Int64 ab 0; Decimal und Double werden immer abgelehnt, auch ohne Nachkommaanteil (1e2,
# Zahlen ueber Int64, PowerShell 7 liefert 100.0 als Double 100). Die Typspalte haelt das Verhalten von 5.1 fest.
Describe "incremental updater manifest size check" {
  BeforeAll {
    $script:SizeCheckAst = Get-UpdaterFunctions @("Test-ManifestSize") | Select-Object -First 1
  }

  It "defines Test-ManifestSize in the updater" {
    $script:SizeCheckAst | Should -Not -BeNullOrEmpty
  }

  It "reads <literal> as <type> and returns <accepted>" -ForEach @(
    @{ literal = "0"; type = "Int32"; accepted = $true },
    @{ literal = "100"; type = "Int32"; accepted = $true },
    @{ literal = "-0"; type = "Int32"; accepted = $true },
    @{ literal = "9999999999"; type = "Int64"; accepted = $true },
    @{ literal = "9223372036854775807"; type = "Int64"; accepted = $true },
    @{ literal = "100.0"; type = "Decimal"; accepted = $false },
    @{ literal = "0.0"; type = "Decimal"; accepted = $false },
    @{ literal = "1.5"; type = "Decimal"; accepted = $false },
    @{ literal = "1e2"; type = "Double"; accepted = $false },
    @{ literal = "1E2"; type = "Double"; accepted = $false },
    @{ literal = "99999999999999999999"; type = "Decimal"; accepted = $false },
    @{ literal = "-1"; type = "Int32"; accepted = $false },
    @{ literal = "-9999999999"; type = "Int64"; accepted = $false },
    @{ literal = '"100"'; type = "String"; accepted = $false },
    @{ literal = "true"; type = "Boolean"; accepted = $false },
    @{ literal = "null"; type = "null"; accepted = $false },
    @{ literal = "[100]"; type = "Object[]"; accepted = $false },
    @{ literal = '{"v":100}'; type = "PSCustomObject"; accepted = $false }
  ) {
    . ([scriptblock]::Create($script:SizeCheckAst.Extent.Text))
    $value = (ConvertFrom-Json ('{"v":' + $literal + '}')).v
    $actualType = if ($null -eq $value) { "null" } else { $value.GetType().Name }

    $actualType | Should -Be $type
    Test-ManifestSize $value | Should -Be $accepted
  }

  It "rejects a double without fraction as PowerShell 7 reads 100.0 (<value>)" -ForEach @(
    @{ value = [double]100 },
    @{ value = [double]0 },
    @{ value = [decimal]100 }
  ) {
    . ([scriptblock]::Create($script:SizeCheckAst.Extent.Text))

    Test-ManifestSize $value | Should -Be $false
  }
}

Describe "incremental updater path guard before recursive delete" {
  BeforeAll {
    $script:PathBelowAst = Get-UpdaterFunctions @("Assert-PathBelow") | Select-Object -First 1
  }

  It "defines Assert-PathBelow in the updater" {
    $script:PathBelowAst | Should -Not -BeNullOrEmpty
  }

  It "accepts <path> strictly below the parent" -ForEach @(
    @{ path = "abc" },
    @{ path = "abc\def" },
    @{ path = "abc\..\def" }
  ) {
    . ([scriptblock]::Create($script:PathBelowAst.Extent.Text))
    $parent = Join-Path $TestDrive "svc\cache"
    { Assert-PathBelow (Join-Path $parent $path) $parent } | Should -Not -Throw
  }

  It "rejects <path> that is not strictly below the parent" -ForEach @(
    @{ path = "" },
    @{ path = "." },
    @{ path = ".." },
    @{ path = "..\..\_deploy" },
    @{ path = "abc\..\..\x" },
    @{ path = "..\cache-evil\x" }
  ) {
    . ([scriptblock]::Create($script:PathBelowAst.Extent.Text))
    $parent = Join-Path $TestDrive "svc\cache"
    $target = if ($path) { Join-Path $parent $path } else { $parent }
    { Assert-PathBelow $target $parent } | Should -Throw "*nicht strikt unterhalb*"
  }

  It "stops Ensure-BundleCache before deleting a path outside the cache, even without the manifest validation" {
    $source = (Get-UpdaterFunctions @("Assert-PathBelow", "Test-BundleCacheMatchesManifest", "Ensure-BundleCache") | ForEach-Object { $_.Extent.Text }) -join "`n"
    . ([scriptblock]::Create($source))
    $base = Join-Path $TestDrive "guard"
    $cache = Join-Path $base "svc\cache"
    $victim = Join-Path $base "_deploy"
    New-Item -ItemType Directory -Force -Path $cache, $victim | Out-Null
    Set-Content -LiteralPath (Join-Path $victim "keep.txt") -Value "keep" -Encoding ASCII
    $bundle = [pscustomobject]@{ classification = "third-party-dependencies"; contentSha256 = '..\..\_deploy' }
    $manifest = [pscustomobject]@{ files = @([pscustomobject]@{ path = "lib/dep.jar"; classification = "third-party-dependencies"; sha256 = "x"; size = 1 }) }

    { Ensure-BundleCache $manifest $bundle $cache $base } | Should -Throw "*nicht strikt unterhalb*"
    Test-Path -LiteralPath (Join-Path $victim "keep.txt") -PathType Leaf | Should -Be $true
  }

  It "guards every recursive Remove-Item with Assert-PathBelow on the line before" {
    $lines = @(Get-Content -LiteralPath $script:UpdaterPath)
    $recursive = 0
    for ($i = 0; $i -lt $lines.Count; $i++) {
      if ($lines[$i] -match '\bRemove-Item\b' -and $lines[$i] -match '-Recurse') {
        $recursive++
        $lines[$i - 1] | Should -Match 'Assert-PathBelow'
      }
    }
    $recursive | Should -BeGreaterThan 0
  }
}

# Zip-Slip-Schutz vor Expand-Archive im Bundle-Cache. Muster: keel-platform-infrastructure,
# scripts/update-incremental-kpl-deployment.Tests.ps1 (Describe "archive entry check before extraction"), hier
# zusaetzlich mit der Sperre fuer ein nicht leeres Archiv ohne Eintraege und der Maskierung von U+2028/U+2029.
# Alle boesartigen Archive entstehen zur Laufzeit unter TestDrive (ZipArchive.CreateEntry ohne Normalisierung oder
# gezielt veraenderte Bytes), keines liegt als Binaerdatei im Repository.
Describe "incremental updater archive entry check before extraction" {
  BeforeAll {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $script:ArchiveFunctionNames = @("Format-SafeLogText", "Get-ArchiveEntryViolation", "Assert-ArchiveEntriesSafe")
    $script:ArchiveFunctionAsts = Get-UpdaterFunctions $script:ArchiveFunctionNames
    # Assert-ArchiveEntriesSafe ruft Get-ArchiveEntryViolation und Format-SafeLogText auf; die drei Funktionen werden
    # gemeinsam in den Testbereich geladen
    $script:ArchiveCheckSource = (@($script:ArchiveFunctionAsts) | ForEach-Object { $_.Extent.Text }) -join "`r`n"
    if (-not $script:ArchiveCheckSource) { $script:ArchiveCheckSource = "# Funktionen fehlen im Updater" }

    # ZIP mit genau diesen rohen Eintragsnamen (ZipArchive.CreateEntry, keine Normalisierung); Eintraege mit / oder \
    # am Ende sind Ordner ohne Inhalt, alle anderen enthalten "x"
    function New-RawZip([string]$Path, [string[]]$EntryNames) {
      New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
      $archive = [System.IO.Compression.ZipFile]::Open($Path, [System.IO.Compression.ZipArchiveMode]::Create)
      try {
        foreach ($name in $EntryNames) {
          $entry = $archive.CreateEntry($name)
          if (-not ($name.EndsWith("/") -or $name.EndsWith("\"))) {
            $stream = $entry.Open()
            try {
              $bytes = [System.Text.Encoding]::ASCII.GetBytes("x")
              $stream.Write($bytes, 0, $bytes.Length)
            } finally {
              $stream.Dispose()
            }
          }
        }
      } finally {
        $archive.Dispose()
      }
    }

    # Leeres ZIP (nur der 22 Byte lange Endsatz, wie ZipOutputStream ihn fuer ein Bundle ohne Dateien schreibt) mit
    # angehaengtem Archivkommentar: lesbar, keine Eintraege, aber laenger als ein leeres Archiv
    function New-CommentOnlyZip([string]$Path) {
      New-RawZip $Path @()
      $bytes = [System.IO.File]::ReadAllBytes($Path)
      $comment = [System.Text.Encoding]::ASCII.GetBytes("hidden payload")
      $bytes[20] = [byte]$comment.Length
      $bytes[21] = 0
      [System.IO.File]::WriteAllBytes($Path, [byte[]]($bytes + $comment))
    }

    # ZIP mit lokalen Eintragskoepfen und Daten, dessen Endsatz aber kein Zentralverzeichnis nennt: der ZIP-Leser
    # liefert keine Eintraege, die Datei ist trotzdem nicht leer
    function New-LocalHeadersOnlyZip([string]$Path) {
      New-RawZip $Path @("lib/dep.jar", "../evil.txt")
      $bytes = [System.IO.File]::ReadAllBytes($Path)
      $endOffset = $bytes.Length - 22
      $directoryOffset = [BitConverter]::ToInt32($bytes, $endOffset + 16)
      $end = New-Object byte[] 22
      [Array]::Copy($bytes, $endOffset, $end, 0, 22)
      for ($i = 8; $i -lt 16; $i++) { $end[$i] = 0 }
      [Array]::Copy([BitConverter]::GetBytes([int]$directoryOffset), 0, $end, 16, 4)
      $local = New-Object byte[] $directoryOffset
      [Array]::Copy($bytes, 0, $local, 0, $directoryOffset)
      [System.IO.File]::WriteAllBytes($Path, [byte[]]($local + $end))
    }

    # ZIP mit einem Eintrag ohne Namen: CreateEntry nimmt keinen leeren Namen an, darum wird im Zentralverzeichnis
    # die Namenslaenge des Eintrags "x" auf 0 gesetzt und das Byte als Eintragskommentar gefuehrt
    function New-EmptyNameZip([string]$Path) {
      New-RawZip $Path @("x")
      $bytes = [System.IO.File]::ReadAllBytes($Path)
      $directoryOffset = [BitConverter]::ToInt32($bytes, $bytes.Length - 22 + 16)
      $bytes[$directoryOffset + 28] = 0
      $bytes[$directoryOffset + 29] = 0
      $bytes[$directoryOffset + 32] = 1
      $bytes[$directoryOffset + 33] = 0
      [System.IO.File]::WriteAllBytes($Path, $bytes)
    }

    # Archiv nach Art: raw (New-RawZip mit $EntryNames), comment (New-CommentOnlyZip), local (New-LocalHeadersOnlyZip)
    function Write-TestArchive([string]$Path, [string]$Kind, [string[]]$EntryNames) {
      switch ($Kind) {
        "raw" { New-RawZip $Path $EntryNames }
        "comment" { New-CommentOnlyZip $Path }
        "local" { New-LocalHeadersOnlyZip $Path }
        default { throw "Unbekannte Archivart $Kind" }
      }
    }

    # Updater-Lauf aus einem Asset-Ordner: das Drittanbieter-Bundle third.zip entsteht mit Write-TestArchive (Cache
    # fehlt), Snapshot- und interne Bundles liegen leer im Cache. files[] nennt $LibPath (eine Datei mit Inhalt "x");
    # ohne $LibPath hat das Drittanbieter-Bundle keine Dateien.
    function New-BundleArchiveFixture([string]$Name, [string]$Kind, [string[]]$EntryNames, [string]$LibPath) {
      $base = Join-Path $TestDrive $Name
      $root = Join-Path $base "svc"
      $assets = Join-Path $base "assets"
      New-Item -ItemType Directory -Force -Path $assets, (Join-Path $root "current") | Out-Null
      Set-Content -LiteralPath (Join-Path $root "current\sentinel.txt") -Value "previous release" -Encoding ASCII
      $app = Join-Path $assets "app.jar"
      Set-Content -LiteralPath $app -Value "app" -Encoding ASCII
      $bundleAsset = Join-Path $assets "third.zip"
      Write-TestArchive $bundleAsset $Kind $EntryNames
      $libSample = Join-Path $base "lib-sample.bin"
      [System.IO.File]::WriteAllBytes($libSample, [System.Text.Encoding]::ASCII.GetBytes("x"))
      $files = @(@{ path = "application/app.jar"; fileName = "app.jar"; classification = "application"; sha256 = Get-TestSha256 $app; size = (Get-Item -LiteralPath $app).Length })
      $thirdCount = 0
      if ($LibPath) {
        $files += @{ path = $LibPath; fileName = (Split-Path -Leaf $LibPath); classification = "third-party-dependencies"; sha256 = Get-TestSha256 $libSample; size = 1 }
        $thirdCount = 1
      }
      $manifest = @{
        schemaVersion = 1
        applicationArtifact = @{ path = "application/app.jar"; fileName = "app.jar"; sha256 = Get-TestSha256 $app; size = (Get-Item -LiteralPath $app).Length }
        bundles = @(
          @{ classification = "snapshot-dependencies"; fileName = "snapshot.zip"; contentSha256 = (Get-LabelSha256 "zip-snapshot"); sha256 = (Get-LabelSha256 "unused"); size = 0; fileCount = 0 },
          @{ classification = "internal-dependencies"; fileName = "internal.zip"; contentSha256 = (Get-LabelSha256 "zip-internal"); sha256 = (Get-LabelSha256 "unused"); size = 0; fileCount = 0 },
          @{ classification = "third-party-dependencies"; fileName = "third.zip"; contentSha256 = (Get-LabelSha256 "zip-third"); sha256 = Get-TestSha256 $bundleAsset; size = (Get-Item -LiteralPath $bundleAsset).Length; fileCount = $thirdCount }
        )
        files = $files
        summary = @{ fileCount = $files.Count }
      }
      $manifest | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $assets "deployment-manifest.json") -Encoding UTF8
      foreach ($label in @("zip-snapshot", "zip-internal")) {
        New-Item -ItemType Directory -Force -Path (Join-Path $root ("cache\" + (Get-LabelSha256 $label))) | Out-Null
      }
      @{ Base = $base; Root = $root; Assets = $assets; BundleCache = (Join-Path $root ("cache\" + (Get-LabelSha256 "zip-third"))) }
    }

    # Nichts entpackt und nichts getauscht: Bundle-Cache fehlt, alter Stand liegt unveraendert in current
    function Assert-NothingExtracted([hashtable]$Fixture) {
      Test-Path -LiteralPath $Fixture.BundleCache | Should -Be $false
      @(Get-ChildItem -LiteralPath $Fixture.Base -Recurse -Force -Filter "evil.txt").Count | Should -Be 0
      Test-Path -LiteralPath (Join-Path $Fixture.Root "current\sentinel.txt") -PathType Leaf | Should -Be $true
      Test-Path -LiteralPath (Join-Path $Fixture.Root "current\deployment-manifest.json") | Should -Be $false
    }
  }

  It "defines <name> in the updater" -ForEach @(
    @{ name = "Format-SafeLogText" },
    @{ name = "Get-ArchiveEntryViolation" },
    @{ name = "Assert-ArchiveEntriesSafe" }
  ) {
    @($script:ArchiveFunctionAsts | Where-Object { $_.Name -eq $name }).Count | Should -Be 1
  }

  It "masks the control or line separator character <label> in log text" -ForEach @(
    @{ label = "NUL"; text = "a" + [char]0x00 + "b"; expected = 'a\u0000b' },
    @{ label = "TAB"; text = "a" + [char]0x09 + "b"; expected = 'a\u0009b' },
    @{ label = "LF"; text = "a" + [char]0x0A + "b"; expected = 'a\u000Ab' },
    @{ label = "CR"; text = "a" + [char]0x0D + "b"; expected = 'a\u000Db' },
    @{ label = "CRLF"; text = "a" + [char]0x0D + [char]0x0A + "b"; expected = 'a\u000D\u000Ab' },
    @{ label = "ESC"; text = "a" + [char]0x1B + "b"; expected = 'a\u001Bb' },
    @{ label = "DEL"; text = "a" + [char]0x7F + "b"; expected = 'a\u007Fb' },
    @{ label = "U+0085"; text = "a" + [char]0x85 + "b"; expected = 'a\u0085b' },
    @{ label = "U+2028"; text = "a" + [char]0x2028 + "b"; expected = 'a\u2028b' },
    @{ label = "U+2029"; text = "a" + [char]0x2029 + "b"; expected = 'a\u2029b' },
    @{ label = "U+2028 forged log line"; text = "lib/x.jar" + [char]0x2028 + "DEPLOY SUCCESS"; expected = 'lib/x.jar\u2028DEPLOY SUCCESS' }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))

    Format-SafeLogText $text | Should -BeExactly $expected
  }

  It "leaves log text without control or line separator characters unchanged (<label>)" -ForEach @(
    @{ label = "empty"; text = "" },
    @{ label = "path"; text = "lib/sub\x-1.0.jar" },
    @{ label = "space and quote"; text = "lib/a b'c.jar" },
    @{ label = "non-ASCII letter"; text = "lib/" + [char]0x00E9 + ".jar" },
    @{ label = "U+2027 next to the separators"; text = "lib/a" + [char]0x2027 + "b.jar" }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))

    Format-SafeLogText $text | Should -BeExactly $text
  }

  # Die Namen werden direkt an Get-ArchiveEntryViolation gegeben: der ZIP-Schreiber von Windows PowerShell 5.1 (.NET
  # Framework) nimmt ASCII-Steuerzeichen (LF, CR, TAB, ESC) im Namen nicht an, ein Archiv mit solchen Namen laesst
  # sich im Test dort nicht bauen. Mit DEL, U+0085, U+2028 und U+2029 geht es; siehe die folgenden Tests.
  It "rejects the entry name with <label> as its own reason and masks it in the message" -ForEach @(
    @{ label = "LF forged log line"; entry = "lib/x.jar" + [char]0x0A + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u000ADEPLOY SUCCESS' },
    @{ label = "CRLF forged log line"; entry = "lib/x.jar" + [char]0x0D + [char]0x0A + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u000D\u000ADEPLOY SUCCESS' },
    @{ label = "TAB"; entry = "lib/a" + [char]0x09 + "b.jar"; masked = 'lib/a\u0009b.jar' },
    @{ label = "ESC"; entry = "lib/" + [char]0x1B + "red.jar"; masked = 'lib/\u001Bred.jar' },
    @{ label = "NUL"; entry = "lib/a" + [char]0x00 + "b.jar"; masked = 'lib/a\u0000b.jar' },
    @{ label = "DEL"; entry = "lib/a" + [char]0x7F + "b.jar"; masked = 'lib/a\u007Fb.jar' },
    @{ label = "U+0085"; entry = "lib/a" + [char]0x85 + "b.jar"; masked = 'lib/a\u0085b.jar' },
    @{ label = "U+2028 forged log line"; entry = "lib/x.jar" + [char]0x2028 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2028DEPLOY SUCCESS' },
    @{ label = "U+2029 forged log line"; entry = "lib/x.jar" + [char]0x2029 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2029DEPLOY SUCCESS' },
    @{ label = "dot-dot plus LF"; entry = "../evil" + [char]0x0A + "DEPLOY SUCCESS"; masked = '../evil\u000ADEPLOY SUCCESS' },
    @{ label = "dot-dot plus ESC"; entry = "lib/../" + [char]0x1B + "evil.txt"; masked = 'lib/../\u001Bevil.txt' }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))

    $message = Get-ArchiveEntryViolation "C:\bundles\bundle.zip" $entry "C:\cache\content\"

    # Eigener Grund vor allen anderen Pruefungen, Name nur in maskierter Form
    $message | Should -BeExactly ("Archiv 'C:\bundles\bundle.zip' enthaelt unzulaessigen Eintrag '" + $masked + "' (Steuerzeichen im Namen) - nichts entpackt, Abbruch vor dem Stop.")
    # Kein Zeilenumbruch und kein anderes Steuer- oder Trennzeichen: die Meldung bleibt genau eine Logzeile
    $message | Should -Not -Match '[\x00-\x1F\x7F-\x9F\u2028\u2029]'
  }

  It "rejects the archive entry with <label> and does not extract anything" -ForEach @(
    @{ label = "DEL"; entry = "lib/a" + [char]0x7F + "b.jar"; masked = 'lib/a\u007Fb.jar' },
    @{ label = "U+0085"; entry = "lib/x.jar" + [char]0x85 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u0085DEPLOY SUCCESS' },
    @{ label = "U+2028"; entry = "lib/x.jar" + [char]0x2028 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2028DEPLOY SUCCESS' },
    @{ label = "U+2029"; entry = "lib/x.jar" + [char]0x2029 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2029DEPLOY SUCCESS' }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive ("unit-ctrl-" + (Get-LabelSha256 $entry).Substring(0, 12))
    $archive = Join-Path $base "bundle.zip"
    $destination = Join-Path $base "cache\content"
    New-RawZip $archive @("lib/ok.jar", $entry)

    { Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath $destination } |
      Should -Throw ("*'" + $masked + "' (Steuerzeichen im Namen) - nichts entpackt*")
    Test-Path -LiteralPath $destination | Should -Be $false
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "accepts a benign entry name in Get-ArchiveEntryViolation" {
    . ([scriptblock]::Create($script:ArchiveCheckSource))

    Get-ArchiveEntryViolation "C:\bundles\bundle.zip" "lib/sub/x-1.0.jar" "C:\cache\content\" | Should -BeNullOrEmpty
  }

  It "rejects an empty entry name in Get-ArchiveEntryViolation (<label>)" -ForEach @(
    @{ label = "empty string"; entry = "" },
    @{ label = "null"; entry = $null }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))

    Get-ArchiveEntryViolation "C:\bundles\bundle.zip" $entry "C:\cache\content\" |
      Should -BeExactly "Archiv 'C:\bundles\bundle.zip' enthaelt unzulaessigen Eintrag '' (leerer Name) - nichts entpackt, Abbruch vor dem Stop."
  }

  It "rejects an archive entry without a name and does not extract anything" {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive "unit-empty-name"
    $archive = Join-Path $base "bundle.zip"
    $destination = Join-Path $base "cache\content"
    New-EmptyNameZip $archive

    { Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath $destination } |
      Should -Throw "*Eintrag '' (leerer Name) - nichts entpackt*"
    Test-Path -LiteralPath $destination | Should -Be $false
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "rejects the archive entry <entry> with the reason <reason> and names it" -ForEach @(
    @{ entry = "../evil.txt"; reason = "..-Segment" },
    @{ entry = "..\evil.txt"; reason = "..-Segment" },
    @{ entry = "a/../../evil.txt"; reason = "..-Segment" },
    @{ entry = "a\..\..\evil.txt"; reason = "..-Segment" },
    @{ entry = "lib/../evil.txt"; reason = "..-Segment" },
    @{ entry = "lib/.."; reason = "..-Segment" },
    @{ entry = "/evil.txt"; reason = "absoluter Pfad oder UNC" },
    @{ entry = "\evil.txt"; reason = "absoluter Pfad oder UNC" },
    @{ entry = "\\server\share\evil.txt"; reason = "absoluter Pfad oder UNC" },
    @{ entry = "//server/share/evil.txt"; reason = "absoluter Pfad oder UNC" },
    @{ entry = "C:/evil.txt"; reason = "Laufwerksangabe oder Datenstrom" },
    @{ entry = "C:\evil.txt"; reason = "Laufwerksangabe oder Datenstrom" },
    @{ entry = "C:evil.txt"; reason = "Laufwerksangabe oder Datenstrom" },
    @{ entry = "lib/x.jar:evil"; reason = "Laufwerksangabe oder Datenstrom" },
    @{ entry = "lib/x.jar::`$DATA"; reason = "Laufwerksangabe oder Datenstrom" },
    @{ entry = "."; reason = "Ziel nicht unterhalb von" },
    @{ entry = "./"; reason = "Ziel nicht unterhalb von" },
    @{ entry = "lib/x?.jar"; reason = "Ziel nicht unterhalb von" }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive ("unit-" + (Get-LabelSha256 $entry).Substring(0, 12))
    $archive = Join-Path $base "bundle.zip"
    $destination = Join-Path $base "cache\content"
    New-RawZip $archive @("lib/ok.jar", $entry)

    $failure = $null
    try {
      Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath $destination
    } catch {
      $failure = $_.Exception.Message
    }

    $failure | Should -Not -BeNullOrEmpty
    $failure.Contains("enthaelt unzulaessigen Eintrag '" + $entry + "' (" + $reason) | Should -BeTrue
    $failure.Contains("nichts entpackt") | Should -BeTrue
    Test-Path -LiteralPath $destination | Should -Be $false
    @(Get-ChildItem -LiteralPath $base -Recurse -Force -Filter "evil.txt").Count | Should -Be 0
    # Das Archiv ist wieder geschlossen
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "rejects an archive that is not empty but lists no entries (<label>)" -ForEach @(
    @{ label = "archive comment only"; kind = "comment" },
    @{ label = "local entries without central directory"; kind = "local" }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive ("unit-noentries-" + (Get-LabelSha256 $label).Substring(0, 12))
    $archive = Join-Path $base "bundle.zip"
    $destination = Join-Path $base "cache\content"
    Write-TestArchive $archive $kind @()
    $reader = [System.IO.Compression.ZipFile]::OpenRead($archive)
    try { $reader.Entries.Count | Should -Be 0 } finally { $reader.Dispose() }
    (Get-Item -LiteralPath $archive).Length | Should -BeGreaterThan 22

    { Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath $destination } |
      Should -Throw ("*Archiv '" + $archive + "' enthaelt keine Eintraege, ist aber nicht leer*nichts entpackt*")
    Test-Path -LiteralPath $destination | Should -Be $false
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "accepts an empty archive as the DistBuilder writes it for a bundle without files" {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive "unit-empty-archive"
    $archive = Join-Path $base "bundle.zip"
    New-RawZip $archive @()
    (Get-Item -LiteralPath $archive).Length | Should -Be 22

    { Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath (Join-Path $base "cache\content") } | Should -Not -Throw
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "accepts nested entries, folder entries and both separators (destination <destination>)" -ForEach @(
    @{ destination = "cache\content" },
    @{ destination = "cache\content\" },
    @{ destination = "CACHE\Content" }
  ) {
    . ([scriptblock]::Create($script:ArchiveCheckSource))
    $base = Join-Path $TestDrive ("unit-ok-" + (Get-LabelSha256 $destination).Substring(0, 12))
    $archive = Join-Path $base "bundle.zip"
    New-RawZip $archive @("lib/", "lib/x.jar", "lib/sub/y.jar", "lib\z.jar", "lib/..x.jar", "lib/a..b.jar")

    { Assert-ArchiveEntriesSafe -ArchivePath $archive -DestinationPath (Join-Path $base $destination) } | Should -Not -Throw
    { Remove-Item -LiteralPath $archive -Force } | Should -Not -Throw
  }

  It "checks the archive entries after the SHA check and right before every Expand-Archive" {
    $lines = @(Get-Content -LiteralPath $script:UpdaterPath)
    $expands = 0
    for ($i = 0; $i -lt $lines.Count; $i++) {
      if ($lines[$i] -match '^\s*Expand-Archive\s+-LiteralPath\s+(\$\w+)\s+-DestinationPath\s+(\$\w+)') {
        $expands++
        $archiveVariable = [regex]::Escape($Matches[1])
        $destinationVariable = [regex]::Escape($Matches[2])
        $window = @($lines[[Math]::Max(0, $i - 3)..($i - 1)])
        $checks = @($window | Where-Object { $_ -match ('^\s*Assert-ArchiveEntriesSafe\s+-ArchivePath\s+' + $archiveVariable + '\s+-DestinationPath\s+' + $destinationVariable + '\s*$') })
        $checks.Count | Should -Be 1
      }
    }
    $expands | Should -BeGreaterThan 0
    $source = (Get-UpdaterFunctions @("Ensure-BundleCache") | Select-Object -First 1).Extent.Text
    $source.IndexOf("Bundle SHA mismatch") | Should -BeGreaterThan 0
    $source.IndexOf("Assert-ArchiveEntriesSafe") | Should -BeGreaterThan $source.IndexOf("Bundle SHA mismatch")
  }

  It "stops the updater on the bundle entry <entry> before extracting anything" -ForEach @(
    @{ entry = "../evil.txt" },
    @{ entry = "..\evil.txt" },
    @{ entry = "a/../../evil.txt" },
    @{ entry = "/evil.txt" },
    @{ entry = "\evil.txt" },
    @{ entry = "C:/evil.txt" },
    @{ entry = "C:evil.txt" },
    @{ entry = "lib/dep.jar:evil.txt" },
    @{ entry = "./" }
  ) {
    $fixture = New-BundleArchiveFixture ("zip-" + (Get-LabelSha256 $entry).Substring(0, 12)) "raw" @("lib/dep.jar", $entry) "lib/dep.jar"

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets }

    $result.Failure | Should -Not -BeNullOrEmpty
    $result.Failure.Contains("'" + $entry + "'") | Should -BeTrue
    $result.Failure.Contains("nichts entpackt") | Should -BeTrue
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    Assert-NothingExtracted $fixture
    @(Get-ChildItem -LiteralPath $fixture.Root -Recurse -Force -Filter "dep.jar").Count | Should -Be 0
  }

  It "stops the updater on a bundle entry with <label> before extracting anything and keeps the log to one line" -ForEach @(
    @{ label = "U+0085"; entry = "lib/x.jar" + [char]0x85 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u0085DEPLOY SUCCESS' },
    @{ label = "U+2028"; entry = "lib/x.jar" + [char]0x2028 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2028DEPLOY SUCCESS' },
    @{ label = "U+2029"; entry = "lib/x.jar" + [char]0x2029 + "DEPLOY SUCCESS"; masked = 'lib/x.jar\u2029DEPLOY SUCCESS' }
  ) {
    $fixture = New-BundleArchiveFixture ("zip-ctrl-" + (Get-LabelSha256 $entry).Substring(0, 12)) "raw" @("lib/dep.jar", $entry) "lib/dep.jar"

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets }

    $result.Failure | Should -Not -BeNullOrEmpty
    $result.Failure.Contains($masked) | Should -BeTrue
    $result.Failure.Contains("Steuerzeichen im Namen") | Should -BeTrue
    $result.Failure | Should -Not -Match '[\x00-\x1F\x7F-\x9F\u2028\u2029]'
    # Der Name steht nirgends im Log roh, und keine Zeile meldet einen vorgetaeuschten Erfolg
    $result.Output.Contains($entry) | Should -BeFalse
    @($result.Output -split "\r?\n|\u0085|\u2028|\u2029" | Where-Object { $_ -match 'DEPLOY SUCCESS' }).Count | Should -Be 0
    Assert-NothingExtracted $fixture
  }

  It "stops the updater on a bundle that is not empty but lists no entries (<label>)" -ForEach @(
    @{ label = "archive comment only"; kind = "comment" },
    @{ label = "local entries without central directory"; kind = "local" }
  ) {
    $fixture = New-BundleArchiveFixture ("zip-noentries-" + (Get-LabelSha256 $label).Substring(0, 12)) $kind @()

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets }

    $result.Failure | Should -BeLike "*enthaelt keine Eintraege, ist aber nicht leer*nichts entpackt*"
    $result.Output | Should -Not -Match "DEPLOY SUCCESS"
    Assert-NothingExtracted $fixture
  }

  It "still deploys a benign bundle with nested entries" {
    $fixture = New-BundleArchiveFixture "zip-benign" "raw" @("lib/", "lib/sub/", "lib/sub/x.bin") "lib/sub/x.bin"

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets }

    $result.Failure | Should -BeNullOrEmpty
    $result.Output | Should -Match "DEPLOY SUCCESS"
    Test-Path -LiteralPath (Join-Path $fixture.BundleCache "lib\sub\x.bin") -PathType Leaf | Should -Be $true
    Test-Path -LiteralPath (Join-Path $fixture.Root "current\lib\sub\x.bin") -PathType Leaf | Should -Be $true
  }

  It "still deploys with an empty bundle archive as the DistBuilder writes it for a classification without files" {
    $fixture = New-BundleArchiveFixture "zip-empty-bundle" "raw" @()

    $result = Invoke-Updater @{ DeploymentRoot = $fixture.Root; AssetsDirectory = $fixture.Assets }

    $result.Failure | Should -BeNullOrEmpty
    $result.Output | Should -Match "DEPLOY SUCCESS"
    Test-Path -LiteralPath $fixture.BundleCache -PathType Container | Should -Be $true
  }
}
