<#
  UniBudget R1 live auth smoke test.
  Run:  powershell -ExecutionPolicy Bypass -File scripts\smoke-auth.ps1 [-BaseUrl http://localhost:8080]
  Asks for a TEST account's email and password. Prints only PASS/FAIL lines: never the password or tokens.
  Requires PowerShell 5.1+ (Windows) or PowerShell 7.
#>
param([string]$BaseUrl = "http://localhost:8080")

$ErrorActionPreference = "Stop"
$api = "$BaseUrl/api/v1"
$failures = 0

function Report($name, $ok, $detail = "") {
    if ($ok) { Write-Host "PASS  $name $detail" -ForegroundColor Green }
    else { Write-Host "FAIL  $name $detail" -ForegroundColor Red; $script:failures++ }
}

function Call($method, $path, $body = $null, $token = $null) {
    $headers = @{}
    if ($token) { $headers["Authorization"] = "Bearer $token" }
    $params = @{ Method = $method; Uri = "$api$path"; Headers = $headers; ContentType = "application/json"; UseBasicParsing = $true }
    if ($body -ne $null) { $params["Body"] = ($body | ConvertTo-Json -Compress) }
    try {
        $r = Invoke-WebRequest @params
        $json = $null
        if ($r.Content) { $json = $r.Content | ConvertFrom-Json }
        return @{ Status = [int]$r.StatusCode; Json = $json }
    } catch {
        $resp = $_.Exception.Response
        if ($resp -eq $null) { throw }
        # Windows PowerShell 5.1 may already have consumed the error body into ErrorDetails.
        $text = $null
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $text = $_.ErrorDetails.Message }
        else { $text = (New-Object System.IO.StreamReader($resp.GetResponseStream())).ReadToEnd() }
        $json = $null
        if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
        return @{ Status = [int]$resp.StatusCode; Json = $json }
    }
}

Write-Host "UniBudget auth smoke test against $BaseUrl" -ForegroundColor Cyan
$health = Call GET "/health"
Report "health" ($health.Status -eq 200 -and $health.Json.data.status -eq "ok") "($($health.Status))"

$email = Read-Host "Test account email"
$secure = Read-Host "Password" -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try { $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }

$login = Call POST "/auth/login" @{ email = $email; password = $password }
$password = $null
$ok = $login.Status -eq 200 -and $login.Json.data.accessToken -and $login.Json.data.refreshToken
Report "login returns tokens" $ok "($($login.Status))"
if (-not $ok) { Write-Host "Stopping: login failed ($($login.Json.error.code))."; exit 1 }
$userId = $login.Json.data.user.id
$access = $login.Json.data.accessToken
$refresh1 = $login.Json.data.refreshToken
Report "login user fields" ($login.Json.data.user.name -and $login.Json.data.user.resumeStep -ne $null -and $login.Json.data.expiresIn -gt 0)

$me = Call GET "/me" $null $access
Report "/me with token" ($me.Status -eq 200 -and $me.Json.data.id -eq $userId) "($($me.Status))"

$noToken = Call GET "/me"
Report "/me without token is 401" ($noToken.Status -eq 401 -and $noToken.Json.error.code -eq "UNAUTHENTICATED")

$r = Call POST "/auth/refresh" @{ refreshToken = $refresh1 }
$ok = $r.Status -eq 200 -and $r.Json.data.refreshToken -and $r.Json.data.refreshToken -ne $refresh1
Report "refresh rotates tokens" $ok "($($r.Status))"
$access2 = $r.Json.data.accessToken
$refresh2 = $r.Json.data.refreshToken

$out = Call POST "/auth/logout" $null $access2
Report "logout" ($out.Status -eq 204) "($($out.Status))"

$after = Call POST "/auth/refresh" @{ refreshToken = $refresh2 }
Report "refresh after logout is 401" ($after.Status -eq 401 -and $after.Json.error.code -eq "INVALID_REFRESH_TOKEN") "($($after.Status))"

$access = $null; $access2 = $null; $refresh1 = $null; $refresh2 = $null
if ($failures -eq 0) { Write-Host "ALL PASSED" -ForegroundColor Green } else { Write-Host "$failures FAILED" -ForegroundColor Red; exit 1 }
