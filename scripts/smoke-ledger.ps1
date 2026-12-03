<#
  UniBudget R2-R4 live smoke test: onboarding, ledger, drafts, duplicates, plans, revision and idempotency.
  Run:  powershell -ExecutionPolicy Bypass -File "C:\Users\MINGEE\IdeaProjects\UniBudget\scripts\smoke-ledger.ps1"
  Uses a TEST account. Prints only PASS/FAIL lines, never the password or tokens.
  If the account is not onboarded yet, it onboards it with demo numbers (RM850 cash, RM280 essentials,
  RM100 reserve, goal RM1,500 with RM150 reserved). Everything else it creates is removed again.
#>
param([string]$BaseUrl = "http://localhost:8080")

$ErrorActionPreference = "Stop"
$api = "$BaseUrl/api/v1"
$failures = 0
$token = $null

function Report($name, $ok, $detail = "") {
    if ($ok) { Write-Host "PASS  $name $detail" -ForegroundColor Green }
    else { Write-Host "FAIL  $name $detail" -ForegroundColor Red; $script:failures++ }
}

function Call($method, $path, $body = $null, [string]$key = $null) {
    $headers = @{}
    if ($script:token) { $headers["Authorization"] = "Bearer $($script:token)" }
    if ($key) { $headers["Idempotency-Key"] = $key }
    $params = @{ Method = $method; Uri = "$api$path"; Headers = $headers; ContentType = "application/json"; UseBasicParsing = $true }
    if ($body -ne $null) { $params["Body"] = ($body | ConvertTo-Json -Compress -Depth 10) }
    try {
        $r = Invoke-WebRequest @params
        $json = $null
        if ($r.Content) { $json = $r.Content | ConvertFrom-Json }
        return @{ Status = [int]$r.StatusCode; Json = $json; Replayed = $r.Headers["Idempotent-Replayed"]; Raw = $r.Content }
    } catch {
        $resp = $_.Exception.Response
        if ($resp -eq $null) { throw }
        $text = $null
        if ($_.ErrorDetails -and $_.ErrorDetails.Message) { $text = $_.ErrorDetails.Message }
        else { $text = (New-Object System.IO.StreamReader($resp.GetResponseStream())).ReadToEnd() }
        $json = $null
        if ($text) { try { $json = $text | ConvertFrom-Json } catch { } }
        return @{ Status = [int]$resp.StatusCode; Json = $json; Replayed = $null; Raw = $text }
    }
}

function NewKey { "smoke-" + [guid]::NewGuid().ToString() }
function Today { (Get-Date).ToString("yyyy-MM-dd") }
function Rev { (Call GET "/financial-profile").Json.revision }

Write-Host "UniBudget R2-R4 smoke test against $BaseUrl" -ForegroundColor Cyan
Report "health" ((Call GET "/health").Status -eq 200)

$email = Read-Host "Test account email"
$secure = Read-Host "Password" -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try { $password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
$login = Call POST "/auth/login" @{ email = $email; password = $password }
$password = $null
if ($login.Status -ne 200) { Write-Host "Login failed ($($login.Json.error.code))."; exit 1 }
$token = $login.Json.data.accessToken
Report "login" $true

# ---- R2: bootstrap and onboarding ----
$boot = Call GET "/bootstrap"
Report "bootstrap" ($boot.Status -eq 200 -and $boot.Json.revision -ne $null -and $boot.Json.data.user.id) "($($boot.Status))"

if (-not $boot.Json.data.user.onboardingComplete) {
    $answer = Read-Host "This account is not onboarded. Onboard it with demo numbers (RM850 cash)? Type YES"
    if ($answer -ne "YES") { Write-Host "Stopped by user."; exit 1 }
    $draft = Call PUT "/onboarding/draft" @{ resumeStep = 2; payload = @{ name = "Smoke" } }
    Report "save onboarding draft" ($draft.Status -eq 200 -and $draft.Json.data.resumeStep -eq 2)
    $me = Call GET "/me"
    Report "/me resumeStep follows draft" ($me.Json.data.resumeStep -eq 2)
    $complete = @{ name = "Darren"; balanceSen = 85000; incomeSen = 120000; essentialSen = 28000; reserveSen = 10000;
        goalName = "Langkawi trip"; goalTerm = "Short-term"; goalTargetSen = 150000; goalAllocationSen = 15000;
        goalDate = "2027-03-01"; history = @(); expectedRevision = $boot.Json.revision }
    $k = NewKey
    $c1 = Call POST "/onboarding/complete" $complete $k
    $s = $c1.Json.data.summary
    Report "onboarding complete" ($c1.Status -eq 200 -and $s.balanceSen -eq 85000 -and $s.plannedSen -eq 53000 -and $s.flexibleSen -eq 32000) "($($c1.Status) balance=$($s.balanceSen) planned=$($s.plannedSen) flexible=$($s.flexibleSen))"
    Report "goal became a pinned plan" ($c1.Json.data.plans.Count -eq 1 -and $c1.Json.data.plans[0].pinned -and $c1.Json.data.plans[0].reservedSen -eq 15000)
    $c2 = Call POST "/onboarding/complete" $complete $k
    Report "retry with same key replays" ($c2.Status -eq 200 -and $c2.Replayed -eq "true" -and $c2.Raw -eq $c1.Raw)
    $c3 = Call POST "/onboarding/complete" $complete (NewKey)
    Report "second onboarding rejected" ($c3.Status -eq 409) "($($c3.Status) $($c3.Json.error.code))"
} else {
    Write-Host "Account already onboarded; skipping onboarding checks." -ForegroundColor Yellow
}

$base = (Call GET "/bootstrap").Json.data.summary.balanceSen
Write-Host "Baseline balance: $base sen"

# ---- R3: confirmed transactions, revision, idempotency ----
$k1 = NewKey
$body = @{ name = "Smoke lunch"; amountSen = 1250; type = "Expense"; category = "Food & Beverage"; source = "Manual Entry"; date = (Today); expectedRevision = (Rev) }
$t1 = Call POST "/transactions" $body $k1
Report "create expense 1,250" ($t1.Status -eq 201 -and $t1.Json.data.summary.balanceSen -eq ($base - 1250)) "($($t1.Status))"
$id = $t1.Json.data.record.id
$revAfterCreate = $t1.Json.revision
$t1b = Call POST "/transactions" $body $k1
Report "same key replays, no second charge" ($t1b.Status -eq 201 -and $t1b.Replayed -eq "true" -and (Rev) -eq $revAfterCreate)
$body2 = $body.Clone(); $body2.amountSen = 9999
$t1c = Call POST "/transactions" $body2 $k1
Report "same key, different body is 409" ($t1c.Status -eq 409 -and $t1c.Json.error.code -eq "IDEMPOTENCY_KEY_REUSED")
$noKey = Call POST "/transactions" $body
Report "missing Idempotency-Key is 400" ($noKey.Status -eq 400 -and $noKey.Json.error.code -eq "IDEMPOTENCY_KEY_REQUIRED")

$e1 = Call PATCH "/transactions/$id" @{ amountSen = 1500; expectedRevision = (Rev) }
Report "edit to 1,500 changes by difference" ($e1.Status -eq 200 -and $e1.Json.data.summary.balanceSen -eq ($base - 1500)) "($($e1.Status))"
$stale = Call PATCH "/transactions/$id" @{ amountSen = 2000; expectedRevision = ($e1.Json.revision - 1) }
Report "stale revision is 409, nothing changed" ($stale.Status -eq 409 -and $stale.Json.error.code -eq "STALE_REVISION" -and (Call GET "/bootstrap").Json.data.summary.balanceSen -eq ($base - 1500))
$bad = Call PATCH "/transactions/$id" @{ category = "Uncategorised"; expectedRevision = (Rev) }
Report "invalid edit is 422 with fieldErrors" ($bad.Status -eq 422 -and $bad.Json.error.fieldErrors.category)

$p = Call GET "/transactions/$id/deletion-preview"
Report "deletion preview" ($p.Json.data.balanceBeforeSen -eq ($base - 1500) -and $p.Json.data.balanceAfterSen -eq $base)
$revBeforeDelete = Rev
$d = Call DELETE "/transactions/$id`?expectedRevision=$revBeforeDelete"
Report "delete restores balance" ($d.Status -eq 200 -and $d.Json.data.summary.balanceSen -eq $base)
$d2 = Call DELETE "/transactions/$id`?expectedRevision=$revBeforeDelete"
Report "repeated delete does not reverse twice" ($d2.Status -eq 409 -and (Call GET "/bootstrap").Json.data.summary.balanceSen -eq $base)

# ---- drafts: review, duplicates, confirm ----
$mk = { param($name, $amount, $category) @{ name = $name; amountSen = $amount; type = "Expense"; category = $category; source = "Smart Voice Recorder"; date = (Today); expectedRevision = (Rev) } }
$dA = Call POST "/drafts" (& $mk "Smoke nasi lemak" 550 "Food & Beverage") (NewKey)
$dB = Call POST "/drafts" (& $mk "Smoke unknown" 1290 "Uncategorised") (NewKey)
$dC = Call POST "/drafts" (& $mk "smoke NASI lemak" 550 "Food & Beverage") (NewKey)
Report "drafts do not change balance" ($dC.Json.data.summary.balanceSen -eq $base -and $dC.Json.data.draft.reviewStatus -eq "POSSIBLE_DUPLICATE")
$ids = @($dA.Json.data.draft.draft.id, $dB.Json.data.draft.draft.id, $dC.Json.data.draft.draft.id)
$conf = Call POST "/drafts/confirm" @{ ids = $ids; expectedRevision = (Rev) } (NewKey)
$reasons = ($conf.Json.data.skipped | ForEach-Object { $_.reason }) -join ","
Report "confirm only Ready drafts" ($conf.Json.data.confirmed.Count -eq 1 -and $reasons -eq "NEEDS_REVIEW,POSSIBLE_DUPLICATE" -and $conf.Json.data.summary.balanceSen -eq ($base - 550)) "($reasons)"
Report "confirmed draft keeps its id" ($conf.Json.data.confirmed[0].id -eq $ids[0])

# cleanup
$null = Call DELETE "/drafts/$($ids[1])`?expectedRevision=$(Rev)"
$null = Call DELETE "/drafts/$($ids[2])`?expectedRevision=$(Rev)"
$null = Call DELETE "/transactions/$($ids[0])`?expectedRevision=$(Rev)"
$end = Call GET "/bootstrap"
Report "cleanup restores balance and inbox" ($end.Json.data.summary.balanceSen -eq $base -and $end.Json.data.summary.draftCount -eq 0)

# ---- R4: plans ----
$plansBefore = (Call GET "/plans").Json.data
$cp = Call POST "/plans" @{ name = "Smoke concert"; term = "Long-term"; targetSen = 20000; priorSen = 0; date = "2027-06-01"; pinned = $false; expectedRevision = (Rev) } (NewKey)
$smoke = $cp.Json.data.plans | Where-Object { $_.name -eq "Smoke concert" }
Report "create plan" ($cp.Status -eq 201 -and $smoke -and $cp.Json.data.summary.balanceSen -eq $base)
$leader = $cp.Json.data.plans | Where-Object { $_.status -eq "FUNDING_NEXT" } | Select-Object -First 1
if ($leader -and $leader.id -ne $smoke.id) {
    $tooMuch = Call POST "/plans/$($smoke.id)/allocate" @{ amountSen = 100; expectedRevision = (Rev) } (NewKey)
    Report "non-leader cannot receive funds" ($tooMuch.Status -eq 422 -and $tooMuch.Json.error.code -eq "ALLOCATION_LIMIT_EXCEEDED")
}
$flexBefore = (Call GET "/bootstrap").Json.data.summary.flexibleSen
$pin = Call POST "/plans/$($smoke.id)/priority" @{ action = "pin"; expectedRevision = (Rev) }
$smokeNow = $pin.Json.data.plans | Where-Object { $_.id -eq $smoke.id }
Report "pin plan" ($pin.Status -eq 200 -and $smokeNow.pinned)
if ($smokeNow.status -eq "FUNDING_NEXT" -and $smokeNow.allocationLimitSen -ge 100) {
    $al = Call POST "/plans/$($smoke.id)/allocate" @{ amountSen = 100; expectedRevision = (Rev) } (NewKey)
    Report "allocate 100 lowers flexible, not cash" ($al.Status -eq 200 -and $al.Json.data.summary.flexibleSen -eq ($flexBefore - 100) -and $al.Json.data.summary.balanceSen -eq $base)
}
$del = Call DELETE "/plans/$($smoke.id)`?expectedRevision=$(Rev)"
Report "delete plan releases funds" ($del.Status -eq 200 -and $del.Json.data.summary.flexibleSen -eq $flexBefore -and $del.Json.data.summary.balanceSen -eq $base)
# restore the onboarding goal's pin if this test unpinned it
foreach ($p in $plansBefore) {
    if ($p.pinned) {
        $now = (Call GET "/plans").Json.data | Where-Object { $_.id -eq $p.id }
        if ($now -and -not $now.pinned) { $null = Call POST "/plans/$($p.id)/priority" @{ action = "pin"; expectedRevision = (Rev) } }
    }
}

$page = Call GET "/transactions?limit=1&includeHistory=true"
# Note: an empty array is "falsy" in PowerShell, so check that the property exists rather than its value.
$names = $page.Json.data.PSObject.Properties.Name
Report "pagination envelope" ($page.Status -eq 200 -and ($names -contains "items") -and ($names -contains "nextCursor"))

$null = Call POST "/auth/logout"
$token = $null
if ($failures -eq 0) { Write-Host "ALL PASSED" -ForegroundColor Green } else { Write-Host "$failures FAILED" -ForegroundColor Red; exit 1 }
