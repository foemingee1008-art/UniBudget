<#
  UniBudget AI live smoke test: copilot, categorize (ILMU path), voice extract (clean and ambiguous),
  voice transcribe and receipt scan, all with synthetic data. Nothing is saved.
  Run:  powershell -ExecutionPolicy Bypass -File "C:\Users\MINGEE\IdeaProjects\UniBudget\scripts\smoke-ai.ps1" -BaseUrl https://unibudget-staging.onrender.com
  Costs about RM0.01 of ILMU credit per run. Prints only results, never the password or tokens.
#>
param([string]$BaseUrl = "http://localhost:8080")

$ErrorActionPreference = "Stop"
$api = "$BaseUrl/api/v1"
$failures = 0
$token = $null
$work = Join-Path $env:TEMP "unibudget-smoke-ai"
New-Item -ItemType Directory -Force $work | Out-Null

function Report($name, $ok, $detail = "") {
    if ($ok) { Write-Host "PASS  $name $detail" -ForegroundColor Green }
    else { Write-Host "FAIL  $name $detail" -ForegroundColor Red; $script:failures++ }
}

function Call($method, $path, $body = $null) {
    $headers = @{}
    if ($script:token) { $headers["Authorization"] = "Bearer $($script:token)" }
    $params = @{ Method = $method; Uri = "$api$path"; Headers = $headers; ContentType = "application/json; charset=utf-8"; UseBasicParsing = $true }
    if ($body -ne $null) { $params["Body"] = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Compress -Depth 10)) }
    try {
        $r = Invoke-WebRequest @params
        return @{ Status = [int]$r.StatusCode; Json = ($r.Content | ConvertFrom-Json) }
    } catch {
        $resp = $_.Exception.Response
        if ($resp -eq $null) { throw }
        $text = $null
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $text = $_.ErrorDetails.Message }
        $json = $null
        if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
        return @{ Status = [int]$resp.StatusCode; Json = $json }
    }
}

# Multipart upload through curl.exe (built into Windows 10/11). The token goes in a temporary header file.
function Upload($path, $part, $file, $mime, $fields) {
    $hdr = Join-Path $work "auth.txt"
    Set-Content -Path $hdr -Value "Authorization: Bearer $($script:token)" -Encoding ascii
    $out = Join-Path $work "out.json"
    $cargs = @("-s", "-o", $out, "-w", "%{http_code}", "-H", "@$hdr", "-F", "$part=@$file;type=$mime")
    foreach ($k in $fields.Keys) { $cargs += @("--form-string", "$k=$($fields[$k])") }
    $cargs += "$api$path"
    $code = & curl.exe @cargs
    Remove-Item $hdr -Force
    $json = $null
    try { $json = Get-Content $out -Raw -Encoding UTF8 | ConvertFrom-Json } catch { }
    return @{ Status = [int]$code; Json = $json }
}

$email = Read-Host "Account email"
$secure = Read-Host "Password" -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try { $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
$login = Call POST "/auth/login" @{ email = $email; password = $password }
$password = $null
if ($login.Status -ne 200) { Write-Host "Login failed ($($login.Status) $($login.Json.error.code))."; exit 1 }
$token = $login.Json.data.accessToken
Report "login" $true

# 1. Copilot: must be 200; provider ilmu when the key works, local otherwise.
$c = Call POST "/ai/copilot" @{ question = "How is my spending?"; topic = "overview"; source = "Home"; requestId = [guid]::NewGuid().ToString() }
Report "copilot 200" ($c.Status -eq 200) "(status $($c.Status), provider $($c.Json.data.provider))"
Report "copilot uses ILMU" ($c.Json.data.provider -eq "ilmu") "(provider $($c.Json.data.provider))"

# 2. Categorize with a description the local rules do not know, so ILMU is asked.
$k = Call POST "/ai/categorize" @{ description = "Kedai Runcit Ah Seng"; type = "Expense" }
Report "categorize 200" ($k.Status -eq 200) "(category $($k.Json.data.category), source $($k.Json.data.source))"
Report "categorize reached ILMU" ($k.Json.data.source -eq "ilmu") "(source $($k.Json.data.source))"

# 3. Voice extract, clean.
$v = Call POST "/ai/voice/extract" @{ transcript = "I spent six ringgit on lunch today." }
$d = $v.Json.data
Report "voice extract 200" ($v.Status -eq 200) "(status $($v.Status), provider $($d.provider))"
Report "voice extract uses ILMU" ($d.provider -eq "ilmu")
Report "lunch = 600 sen, not blocked" (($d.drafts.Count -eq 1) -and ($d.drafts[0].amountSen -eq 600) -and (-not $d.batchBlocked)) "(drafts $($d.drafts.Count), blocked $($d.batchBlocked))"

# 4. Voice extract, ambiguous: whole batch blocked, no candidate chosen.
$a = Call POST "/ai/voice/extract" @{ transcript = "Dinner RM15 or RM50, I forgot. Bus RM4." }
$ad = $a.Json.data
$dinner = $ad.drafts | Where-Object { $_.amountSen -eq $null } | Select-Object -First 1
Report "ambiguous batch blocked" ($ad.batchBlocked -eq $true) "(reasons $($ad.blockReasons -join ','))"
Report "ambiguous amount left empty" ($dinner -ne $null) "(provider $($ad.provider))"

# 5. Voice transcribe: a computer voice clip made with Windows speech.
$wav = Join-Path $work "clip.wav"
Add-Type -AssemblyName System.Speech
$s = New-Object System.Speech.Synthesis.SpeechSynthesizer
$s.SetOutputToWaveFile($wav); $s.Speak("Today I spent seven ringgit fifty on nasi lemak."); $s.Dispose()
$t = Upload "/ai/voice/transcribe" "audio" $wav "audio/wav" @{ language = "en" }
Report "transcribe 200" ($t.Status -eq 200) "(status $($t.Status) $($t.Json.error.code)) -> $($t.Json.data.transcript)"

# 6. Receipt scan: a drawn synthetic receipt, total RM25.44.
Add-Type -AssemblyName System.Drawing
$png = Join-Path $work "receipt.png"
$bmp = New-Object System.Drawing.Bitmap 480, 640
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.Clear([System.Drawing.Color]::White)
$font = New-Object System.Drawing.Font("Consolas", 16, [System.Drawing.FontStyle]::Bold)
$lines = @("KEDAI BUKU KAMPUS", "Date: 20 Nov 2026  14:32", "", "Notebook A5      RM 12.00", "Pen set          RM 14.00", "",
    "Subtotal         RM 26.00", "SST 6%           RM  1.44", "Discount        -RM  2.00", "TOTAL            RM 25.44", "", "Paid by: Card")
$y = 30
foreach ($l in $lines) { $g.DrawString($l, $font, [System.Drawing.Brushes]::Black, 20, $y); $y += 34 }
$g.Dispose(); $bmp.Save($png, [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
$r = Upload "/ai/receipt/extract" "image" $png "image/png" @{ kind = "receipt" }
Report "receipt 200" ($r.Status -eq 200) "(status $($r.Status) $($r.Json.error.code))"
Report "receipt total 2544 sen" ($r.Json.data.draft.amountSen -eq 2544) "(amount $($r.Json.data.draft.amountSen), blocked $($r.Json.data.batchBlocked))"

Remove-Item $work -Recurse -Force
Write-Host ""
if ($failures -eq 0) { Write-Host "All AI checks passed." -ForegroundColor Green } else { Write-Host "$failures check(s) failed." -ForegroundColor Red }
