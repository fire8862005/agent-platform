param([int]$MdsPort = 8082, [int]$AssistantPort = 8095, [int]$ManagementPort = 9095, [int]$MaxKeyPort = 8096, [int]$TransportPort = 8097, [switch]$IncludeTemporaryTransport)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$handler = [System.Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$client = [System.Net.Http.HttpClient]::new($handler)
$client.Timeout = [TimeSpan]::FromSeconds(10)
$checks = @(
    @{ Name = 'mds-health'; Url = "http://127.0.0.1:$MdsPort/actuator/health"; Method = 'GET'; Expected = 200 },
    @{ Name = 'assistant-health'; Url = "http://127.0.0.1:$ManagementPort/actuator/health"; Method = 'GET'; Expected = 200 },
    @{ Name = 'oidc-discovery'; Url = "http://127.0.0.1:$MaxKeyPort/sign/maxkey/.well-known/openid-configuration"; Method = 'GET'; Expected = 200 },
    @{ Name = 'default-mcp-closed'; Url = "http://127.0.0.1:$AssistantPort/mcp"; Method = 'POST'; Expected = 403 }
)
if ($IncludeTemporaryTransport) {
    $checks += @(
        @{ Name = 'mcp-anonymous'; Url = "http://127.0.0.1:$TransportPort/mcp"; Method = 'POST'; Expected = 401 },
        @{ Name = 'mcp-invalid'; Url = "http://127.0.0.1:$TransportPort/mcp"; Method = 'POST'; Expected = 401; InvalidBearer = $true },
        @{ Name = 'resource-metadata'; Url = "http://127.0.0.1:$TransportPort/.well-known/oauth-protected-resource"; Method = 'GET'; Expected = 200 },
        @{ Name = 'web-entry'; Url = "http://127.0.0.1:$TransportPort/launch/assistant"; Method = 'GET'; Expected = 303 }
    )
}
try {
    $results = foreach ($check in $checks) {
        $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::new($check.Method), $check.Url)
        if ($check.Method -eq 'POST') { $request.Content = [System.Net.Http.StringContent]::new('{}', [Text.Encoding]::UTF8, 'application/json') }
        if ($check.InvalidBearer) { $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', 'stage0-invalid-probe') }
        $response = $null
        try {
            $response = $client.SendAsync($request).GetAwaiter().GetResult()
            $status = [int]$response.StatusCode
            $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            $passed = $status -eq $check.Expected
            if ($check.Name -eq 'oidc-discovery') { $passed = $passed -and (($body | ConvertFrom-Json).issuer -eq "http://127.0.0.1:$MaxKeyPort/sign/maxkey") }
            if ($check.Name -like '*health') { $passed = $passed -and (($body | ConvertFrom-Json).status -eq 'UP') }
            [pscustomobject]@{ name = $check.Name; status = $status; expected = $check.Expected; passed = $passed }
        } catch { [pscustomobject]@{ name = $check.Name; status = 0; expected = $check.Expected; passed = $false } }
        finally { if ($null -ne $response) { $response.Dispose() }; $request.Dispose() }
    }
    $results | ConvertTo-Json
    if (@($results | Where-Object { !$_.passed }).Count -gt 0) { exit 1 }
} finally { $client.Dispose(); $handler.Dispose() }
