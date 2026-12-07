param(
    [string]$JavaHome = $env:JAVA_HOME,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$repo = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$output = Join-Path $repo 'samples\mds-assistant\target\codex-routing-structural-fix-20261205'
[System.IO.Directory]::CreateDirectory($output) | Out-Null
if ([string]::IsNullOrWhiteSpace($JavaHome)) { throw 'Set JAVA_HOME or pass -JavaHome (JDK 25).' }
$java = Join-Path $JavaHome 'bin\java.exe'
$javac = Join-Path $JavaHome 'bin\javac.exe'
if (!(Test-Path -LiteralPath $java) -or !(Test-Path -LiteralPath $javac)) { throw 'JDK tools are unavailable.' }
$env:JAVA_HOME = $JavaHome
$env:PATH = (Join-Path $JavaHome 'bin') + ';' + $env:PATH
Push-Location $repo
try {
    if (!$SkipBuild) {
        & mvn -B -ntp -o -pl 'agent-platform-core,agent-platform-mcp-adapter,samples/mds-assistant' -am test spring-javaformat:validate *> (Join-Path $output 'maven.log')
        if ($LASTEXITCODE -ne 0) { throw 'Maven build failed; inspect output/maven.log.' }
    }
    $report = Join-Path $repo 'samples\mds-assistant\target\surefire-reports\TEST-quick.start.boot.mdsassistant.MdsPlannerRoutingTest.xml'
    [xml]$xmlReport = [System.IO.File]::ReadAllText($report, [System.Text.Encoding]::UTF8)
    $classpath = ($xmlReport.testsuite.properties.property | Where-Object { $_.name -eq 'java.class.path' }).value
    if ([string]::IsNullOrWhiteSpace($classpath)) { throw 'Surefire classpath is unavailable.' }
    $classes = Join-Path $output 'classes'
    [System.IO.Directory]::CreateDirectory($classes) | Out-Null
    & $javac '-J-Dfile.encoding=UTF-8' -encoding UTF-8 -cp $classpath -d $classes (Join-Path $PSScriptRoot 'SystematicRoutingAudit.java') (Join-Path $PSScriptRoot 'ExtendedRoutingAudit.java') (Join-Path $PSScriptRoot 'BoundaryRoutingAudit.java')
    if ($LASTEXITCODE -ne 0) { throw 'Audit driver compilation failed.' }
    $families = @('baseline-types', 'baseline-forms', 'baseline-cardinality', 'baseline-scope', 'baseline-syntax', 'baseline-domainValidation', 'baseline-framework', 'baseline-scopeHttp', 'baseline-capabilityBoundary', 'baseline-stateMatrix', 'grammar', 'coordinated', 'modifiers', 'scopeForms', 'literalIds', 'domainConfig', 'historyRanking', 'globalControls', 'scopeHttpForms', 'historyCatalog', 'keywordTargets', 'malformedTargets', 'malformedMultiplicity', 'versionedModifiers', 'dismissedTargets', 'scopeBoundaryHttp')
    $results = @()
    $failed = $false
    foreach ($family in $families) {
        $auditFamily = $family
        $driverClass = 'quick.start.boot.mdsassistant.ExtendedRoutingAudit'
        if ($family.StartsWith('baseline-')) {
            $auditFamily = $family.Substring(9)
            $driverClass = 'quick.start.boot.mdsassistant.SystematicRoutingAudit'
        }
        if ($family -in @('keywordTargets', 'malformedTargets', 'malformedMultiplicity', 'versionedModifiers', 'dismissedTargets', 'scopeBoundaryHttp')) { $driverClass = 'quick.start.boot.mdsassistant.BoundaryRoutingAudit' }
        $json = Join-Path $output ($family + '.json')
        & $java '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp ($classes + ';' + $classpath) $driverClass $auditFamily $json *> (Join-Path $output ($family + '.log'))
        $auditExit = $LASTEXITCODE
        if ($auditExit -ne 0) { $failed = $true }
        if (!(Test-Path -LiteralPath $json)) { throw ('Audit did not produce a report: ' + $family) }
        $data = [System.IO.File]::ReadAllText($json, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
        $results += [pscustomobject]@{ Family = $family; Cases = $data.cases; Passed = $data.passed; Failed = $data.failed; Exit = $auditExit }
    }
    $resultsJson = ConvertTo-Json -InputObject @($results) -Depth 4
    [System.IO.File]::WriteAllText((Join-Path $output 'audit-runs.json'), $resultsJson + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))
    $results | Format-Table -AutoSize
    Write-Output ('Reports: ' + $output)
    Write-Output 'Exit 1 means unmet audit assertions. Inspect JSON for contract failures; baseline and extensions are reported separately.'
    if ($failed) { exit 1 }
} finally {
    Pop-Location
}
