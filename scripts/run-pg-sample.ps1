[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('booking', 'booking-run', 'support')][string]$Sample,
    [ValidateSet('all', 'start', 'answer', 'approve')][string]$Command = 'all',
    [string]$DatabaseConfigPath = '.local/database.properties'
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
$configPath = if ([IO.Path]::IsPathRooted($DatabaseConfigPath)) { $DatabaseConfigPath } else { Join-Path $repoRoot $DatabaseConfigPath }
$config = @{}
foreach ($line in [IO.File]::ReadAllLines($configPath, [Text.Encoding]::UTF8)) {
    if ($line -match '^\s*([^#=]+?)\s*=(.*)$') { $config[$Matches[1]] = $Matches[2].Trim() }
}
$variables = @{'AGENT_DB_URL'='spring.datasource.url';'AGENT_DB_USERNAME'='spring.datasource.username';'AGENT_DB_PASSWORD'='spring.datasource.password'}
$previous = @{}
foreach ($name in $variables.Keys) {
    if ([string]::IsNullOrWhiteSpace($config[$variables[$name]])) { throw "Missing configuration: $($variables[$name])" }
    $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}
Push-Location $repoRoot
try {
    foreach ($name in $variables.Keys) { [Environment]::SetEnvironmentVariable($name, $config[$variables[$name]], 'Process') }
    . (Join-Path $PSScriptRoot 'use-jdk25.ps1')
    $module = if ($Sample -eq 'support') { 'customer-support-agent' } else { 'booking-agent' }
    $main = switch ($Sample) {
        booking { 'quick.start.boot.agentplatform.sample.booking.BookingDemo' }
        booking-run { 'quick.start.boot.agentplatform.sample.booking.BookingRunDemo' }
        support { 'quick.start.boot.agentplatform.sample.customersupport.PersistentSupportDemo' }
    }
    $javaArguments = "-Dfile.encoding=UTF-8 -cp %classpath $main"
    if ($Sample -eq 'booking-run') { $javaArguments += " $Command" }
    $arguments = @('-B', '-ntp', '-f', "samples/$module/pom.xml", 'compile',
        'org.codehaus.mojo:exec-maven-plugin:3.5.0:exec',
        "-Dexec.executable=$env:JAVA_HOME/bin/java.exe", "-Dexec.args=$javaArguments",
        '-Dspring-javaformat.skip=true')
    & mvn @arguments
    if ($LASTEXITCODE -ne 0) { throw "Sample failed: $Sample" }
}
finally {
    foreach ($name in $variables.Keys) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    Pop-Location
}
