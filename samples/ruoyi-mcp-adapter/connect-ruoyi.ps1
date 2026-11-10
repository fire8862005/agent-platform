param(
    [string]$BaseUrl = 'http://127.0.0.1:18080',
    [string]$Username = 'admin',
    [string]$TenantId = '000000',
    [string]$ClientId = 'e5cd7e4891bf95d1d19206ce24a7b32e',
    [string]$DelegationsFile = (Join-Path $PSScriptRoot '../../target/ruoyi-live/delegations.json'),
    [Parameter(Mandatory = $true)]
    [SecureString]$Password
)

$ErrorActionPreference = 'Stop'
$loginBody = @{
    username = $Username
    tenantId = $TenantId
    password = [Net.NetworkCredential]::new('', $Password).Password
    clientId = $ClientId
    grantType = 'password'
} | ConvertTo-Json -Compress
try {
    $login = Invoke-RestMethod "$BaseUrl/auth/login" -Method Post `
        -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($loginBody))
}
finally {
    $loginBody = $null
}
if ($login.code -ne 200 -or [string]::IsNullOrWhiteSpace($login.data.access_token)) {
    throw 'RuoYi login failed; check the local RuoYi log and the account/client configuration.'
}
$authorization = "Bearer $($login.data.access_token)"
$headers = @{Authorization = $authorization; clientid = $login.data.client_id}
$info = Invoke-RestMethod "$BaseUrl/system/user/getInfo" -Headers $headers
if ($info.code -ne 200 -or [string]::IsNullOrWhiteSpace([string]$info.data.user.userId)) {
    throw 'Cannot establish the authenticated business user.'
}
$tokenBytes = [byte[]]::new(32)
[Security.Cryptography.RandomNumberGenerator]::Fill($tokenBytes)
$mcpToken = [Convert]::ToHexString($tokenBytes).ToLowerInvariant()
$tokenHash = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($mcpToken))).ToLowerInvariant()
$registryPath = [IO.Path]::GetFullPath($DelegationsFile)
$parent = [IO.Path]::GetDirectoryName($registryPath)
[IO.Directory]::CreateDirectory($parent) | Out-Null
# 本机可信操作员维护的凭据文件，禁止提交；生产使用 IdP 与服务端凭据库。
$expirySeconds = [Math]::Min(900, [long]$login.data.expire_in)
if ($expirySeconds -le 0) { throw 'Business token has no usable expiry.' }
$entry = @{
    tokenHash = $tokenHash
    subject = [string]$info.data.user.userId
    resource = 'ruoyi-api'
    headers = @{Authorization = $authorization; clientid = [string]$login.data.client_id}
    expiresAt = [DateTimeOffset]::UtcNow.AddSeconds($expirySeconds).ToString('o')
}
$temporaryPath = Join-Path $parent ([IO.Path]::GetRandomFileName())
$lockHash = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($registryPath.ToLowerInvariant())))
$writer = [Threading.Mutex]::new($false, "Local\AgentPlatformRuoyi_$lockHash")
$ownsWriter = $false
try {
    try {
        $ownsWriter = $writer.WaitOne([TimeSpan]::FromSeconds(10))
    }
    catch [Threading.AbandonedMutexException] {
        $ownsWriter = $true
    }
    if (-not $ownsWriter) { throw 'Another operator is updating this delegation registry.' }
    $entries = @()
    if (Test-Path -LiteralPath $registryPath) {
        $entries = @(ConvertFrom-Json ([IO.File]::ReadAllText($registryPath, [Text.Encoding]::UTF8)))
    }
    # 同一用户重新登录会撤销其旧 MCP 凭据；不同用户记录保留，逐请求读取。
    $entries = @($entries | Where-Object { $_.subject -ne $entry.subject -and [DateTimeOffset]$_.expiresAt -gt [DateTimeOffset]::UtcNow }) + @($entry)
    # 先创建空文件并收紧 ACL，再写入凭据；原子替换避免读到半份配置。
    [IO.File]::WriteAllText($temporaryPath, '', [Text.UTF8Encoding]::new($false))
    $acl = [Security.AccessControl.FileSecurity]::new()
    $acl.SetAccessRuleProtection($true, $false)
    $owner = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl.SetOwner($owner)
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($owner, 'FullControl', 'Allow'))
    Set-Acl -LiteralPath $temporaryPath -AclObject $acl
    [IO.File]::WriteAllText($temporaryPath, (ConvertTo-Json -InputObject $entries -Depth 5), [Text.UTF8Encoding]::new($false))
    [IO.File]::Move($temporaryPath, $registryPath, $true)
}
finally {
    if (Test-Path -LiteralPath $temporaryPath) { Remove-Item -LiteralPath $temporaryPath }
    if ($ownsWriter) { $writer.ReleaseMutex() }
    $writer.Dispose()
}
$env:RUOYI_BASE_URL = $BaseUrl
$env:MCP_DELEGATIONS_FILE = $registryPath
$env:RUOYI_MCP_TOKEN = $mcpToken
$env:SAMPLE_MCP_TOKEN = $mcpToken
$env:MCP_SUBJECT_ID = [string]$entry.subject
$env:MCP_TENANT_ID = $TenantId
$env:MCP_TOKEN_EXPIRES_AT = [string]$entry.expiresAt
$login = $null
$authorization = $null
$headers = $null
$entries = $null
$entry = $null
Write-Host 'Authenticated business delegation created (maximum 15 minutes); tokens are not printed. Registry is private to this Windows user.'
