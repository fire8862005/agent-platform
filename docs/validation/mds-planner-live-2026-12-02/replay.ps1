param(
    [ValidateSet('baseline', 'recheck', 'supplemental')][string]$Mode = 'recheck',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Model = 'qwen3:1.7b'
)
$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$report = Join-Path $repoRoot 'samples/mds-assistant/target/surefire-reports/TEST-quick.start.boot.mdsassistant.MdsQueriesTest.xml'
if (!(Test-Path -LiteralPath $report)) { throw 'Run mvn -pl samples/mds-assistant -am test first.' }
if (!$JavaHome) { throw 'Specify -JavaHome with JDK 25.' }
[xml]$reportXml = Get-Content -LiteralPath $report -Raw -Encoding UTF8
$testClasspath = ($reportXml.testsuite.properties.property | Where-Object { $_.name -eq 'java.class.path' }).value
$runDir = Join-Path $repoRoot ('samples/mds-assistant/target/live-model-replay/' + $Mode)
[IO.Directory]::CreateDirectory($runDir) | Out-Null
$sourceName = if ($Mode -eq 'baseline') { 'LivePlannerProbe-baseline.java.txt' } else { 'LivePlannerProbe.java' }
Copy-Item -LiteralPath (Join-Path $PSScriptRoot $sourceName) -Destination (Join-Path $runDir 'LivePlannerProbe.java')
foreach ($caseFile in @('cases.json', 'recheck-cases.json', 'supplemental-cases.json')) {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $caseFile) -Destination (Join-Path $runDir $caseFile)
}
& (Join-Path $JavaHome 'bin/javac.exe') -encoding UTF-8 -cp $testClasspath -d $runDir (Join-Path $runDir 'LivePlannerProbe.java')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$caseName = switch ($Mode) { 'baseline' { 'cases.json' } 'recheck' { 'recheck-cases.json' } 'supplemental' { 'supplemental-cases.json' } }
& (Join-Path $JavaHome 'bin/java.exe') '-Dfile.encoding=UTF-8' -cp "$runDir;$testClasspath" quick.start.boot.mdsassistant.LivePlannerProbe $runDir $Model $caseName ('-' + $Mode)
exit $LASTEXITCODE
