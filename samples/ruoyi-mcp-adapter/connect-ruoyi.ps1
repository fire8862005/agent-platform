param(
    [string]$BaseUrl = 'http://127.0.0.1:18080',
    [string]$Username = 'admin',
    [string]$ClientId = 'e5cd7e4891bf95d1d19206ce24a7b32e',
    [Parameter(Mandatory = $true)]
    [SecureString]$Password
)

$ErrorActionPreference = 'Stop'
$loginBody = @{
    username = $Username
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
$env:RUOYI_BASE_URL = $BaseUrl
$env:RUOYI_AUTHORIZATION = "Bearer $($login.data.access_token)"
$env:RUOYI_CLIENT_ID = $login.data.client_id
$login = $null
Write-Host 'RuoYi credentials configured in this terminal environment; token is not printed or saved.'
