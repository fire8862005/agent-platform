[CmdletBinding()]
param(
    [string]$ConfigPath = '.local/mds-rag/knowledge.properties',
    [string]$ApplicationConfigPath,
    [string]$DocPath,
    [string]$ComposeFile = $env:AGENT_PLATFORM_POSTGRES_COMPOSE,
    [switch]$Build
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
function Resolve-RepoFile([string]$Value) {
    $candidate = if ([IO.Path]::IsPathRooted($Value)) { $Value } else { Join-Path $repoRoot $Value }
    if (-not (Test-Path -LiteralPath $candidate -PathType Leaf)) {
        throw "File not found: $candidate"
    }
    return (Resolve-Path -LiteralPath $candidate).Path
}

$configFile = Resolve-RepoFile $ConfigPath
$databaseDefaults = Resolve-RepoFile 'config/database.properties'
$databasePrivate = Resolve-RepoFile '.local/database.properties'
$locations = @(
    ('file:' + $databaseDefaults.Replace('\', '/'))
    ('file:' + $databasePrivate.Replace('\', '/'))
    ('file:' + $configFile.Replace('\', '/'))
)
if ($ApplicationConfigPath) {
    $appConfig = Resolve-RepoFile $ApplicationConfigPath
    $locations += 'file:' + $appConfig.Replace('\', '/')
}
$document = ''
if ($DocPath) {
    $document = Resolve-RepoFile $DocPath
    if ([IO.Path]::GetExtension($document) -ine '.docx') {
        throw 'The MDS document parser requires DOCX; convert legacy DOC before importing.'
    }
}

Push-Location $repoRoot
try {
    . (Join-Path $PSScriptRoot 'use-jdk25.ps1')
    if ($Build) {
        & mvn -B -ntp -pl samples/mds-assistant -am -Pmds-rag package '-DskipTests'
        if ($LASTEXITCODE -ne 0) { throw 'MDS package failed.' }
    }
    $jar = Join-Path $repoRoot 'samples/mds-assistant/target/mds-assistant-0.2.0-SNAPSHOT-rag.jar'
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) {
        throw 'Build the MDS application first, or pass -Build.'
    }
    if ($ComposeFile) {
        $compose = Resolve-RepoFile $ComposeFile
        & docker compose -f $compose up -d --wait
        if ($LASTEXITCODE -ne 0) { throw 'The shared PostgreSQL service did not become healthy.' }
    }
    $javaArgs = @('-Dfile.encoding=UTF-8', '-jar', $jar,
        ('--spring.config.additional-location=' + ($locations -join ',')),
        '--mds.knowledge.enabled=true', ('--mds.knowledge.doc-path=' + $document))
    & (Join-Path $env:JAVA_HOME 'bin/java.exe') @javaArgs
    if ($LASTEXITCODE -ne 0) { throw "MDS exited with code $LASTEXITCODE" }
}
finally {
    Pop-Location
}
