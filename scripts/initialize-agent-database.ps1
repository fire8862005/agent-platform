[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$ComposeFile,
    [string]$DatabaseConfigPath = '.local/database.properties'
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path $PSScriptRoot -Parent
$compose = (Resolve-Path -LiteralPath $ComposeFile).Path
$configPath = if ([IO.Path]::IsPathRooted($DatabaseConfigPath)) { $DatabaseConfigPath } else { Join-Path $repoRoot $DatabaseConfigPath }
$config = @{}
foreach ($line in [IO.File]::ReadAllLines($configPath, [Text.Encoding]::UTF8)) {
    if ($line -match '^\s*([^#=]+?)\s*=(.*)$') { $config[$Matches[1]] = $Matches[2].Trim() }
}
$url = $config['spring.datasource.url']
if ($url -notmatch '^jdbc:postgresql://(127\.0\.0\.1|localhost):([0-9]+)/([a-z_][a-z0-9_]*)$') {
    throw 'Expected an explicit local PostgreSQL JDBC URL without connection overrides.'
}
$database = $Matches[3]
$user = $config['spring.datasource.username']
$password = $config['spring.datasource.password']
if ($user -notmatch '^[a-z_][a-z0-9_]*$' -or [string]::IsNullOrWhiteSpace($password) -or $password -match '[\r\n]') {
    throw 'A valid database username and nonempty single-line password are required.'
}
& docker compose -f $compose up -d --wait
if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL did not become healthy.' }
$containers = @(& docker compose -f $compose ps -q postgres-standalone)
if ($LASTEXITCODE -ne 0 -or $containers.Count -ne 1 -or -not $containers[0]) { throw 'Expected one postgres-standalone service.' }
$escaped = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($password))
$sql = "\set app_user '$user'" + [Environment]::NewLine + "\set app_password_b64 '$escaped'" + [Environment]::NewLine + [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'database/agent-platform.sql'), [Text.Encoding]::UTF8)
# UTF-8 输入通过进程流传递，密码不放在命令行，不记录 SQL 正文。
$start = [Diagnostics.ProcessStartInfo]::new('docker')
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.RedirectStandardInput = $true
$start.StandardInputEncoding = [Text.UTF8Encoding]::new($false)
foreach ($argument in @('exec', '-i', $containers[0], 'sh', '-c', 'exec psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"', '--', $database)) { $start.ArgumentList.Add($argument) }
$process = [Diagnostics.Process]::Start($start)
$process.StandardInput.Write($sql)
$process.StandardInput.Close()
$process.WaitForExit()
if ($process.ExitCode -ne 0) { throw 'Database provisioning failed; no credentials were changed.' }
Write-Host 'Agent platform schemas are ready. Existing roles retain their passwords.'
