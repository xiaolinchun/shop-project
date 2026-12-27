# B phase3 smoke test: update / cancel / messages / discovery (checkout)
# Usage: powershell -ExecutionPolicy Bypass -File test-agent-phase3.ps1 [-BaseUrl http://localhost:8080] [-ApiKey grp13-local-dev-key]
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey = "grp13-local-dev-key"
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
$script:pass = 0; $script:fail = 0
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(20)
$version = "2026-11-19"

function Check($name, $condition, $detail = "") {
    if ($condition) { $script:pass++; Write-Host ("[PASS] " + $name) -ForegroundColor Green }
    else { $script:fail++; Write-Host ("[FAIL] " + $name + "  " + $detail) -ForegroundColor Red }
}

function Send($method, $url, $idem, $body, $withAuth = $true, $withVersion = $true) {
    $req = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($method)), $url)
    if ($withAuth) { [void]$req.Headers.TryAddWithoutValidation("Authorization", "Bearer $ApiKey") }
    if ($withVersion) { [void]$req.Headers.TryAddWithoutValidation("API-Version", $version) }
    if ($idem) { [void]$req.Headers.TryAddWithoutValidation("Idempotency-Key", $idem) }
    if ($body) { $req.Content = New-Object System.Net.Http.StringContent($body, [Text.Encoding]::UTF8, "application/json") }
    $resp = $client.SendAsync($req).Result
    $replayed = $null
    if ($resp.Headers.Contains("Idempotent-Replayed")) {
        $replayed = ($resp.Headers.GetValues("Idempotent-Replayed") -join ",")
    }
    return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $resp.Content.ReadAsStringAsync().Result; Replayed = $replayed }
}

Write-Host "===== B phase3 smoke test (update/cancel): $BaseUrl ====="
$createBody = '{"buyer":{"id":"buyer-01","name":"tester","email":"buyer01@example.com"},"line_items":[{"id":"P-6-STD","quantity":1}],"currency":"CNY"}'
$created = Send "POST" "$BaseUrl/checkout_sessions" ([guid]::NewGuid().ToString()) $createBody
Check "T01 create session -> 201" ($created.Status -eq 201) "$($created.Status) $($created.Body)"
$session = $created.Body | ConvertFrom-Json
$id = $session.id
Check "T02 baseline total 159900" ($session.totals[0].amount -eq 159900) "$($created.Body)"

$updateKey = [guid]::NewGuid().ToString()
$updateBody = '{"line_items":[{"id":"P-6-SALE","quantity":2},{"id":"P-5-STD"}]}'
$updated = Send "POST" "$BaseUrl/checkout_sessions/$id" $updateKey $updateBody
Check "T03 update -> 200" ($updated.Status -eq 200) "$($updated.Status) $($updated.Body)"
$upd = $updated.Body | ConvertFrom-Json
Check "T04 update replaces lines and recalculates 279700" ($upd.line_items.Count -eq 2 -and $upd.line_items[0].id -eq "P-6-SALE" -and $upd.line_items[0].unit_price -eq 129900 -and $upd.line_items[0].quantity -eq 2 -and $upd.totals[0].amount -eq 279700) "$($updated.Body)"

$got = Send "GET" "$BaseUrl/checkout_sessions/$id" $null $null
$gotBody = $got.Body | ConvertFrom-Json
Check "T05 GET reflects updated totals" ($got.Status -eq 200 -and $gotBody.totals[0].amount -eq 279700 -and $gotBody.line_items.Count -eq 2) "$($got.Status) $($got.Body)"

$replay = Send "POST" "$BaseUrl/checkout_sessions/$id" $updateKey $updateBody
Check "T06 update same key replay -> Idempotent-Replayed" ($replay.Status -eq 200 -and $replay.Replayed -eq "true") "$($replay.Status) replayed=$($replay.Replayed)"

$empty = Send "POST" "$BaseUrl/checkout_sessions/$id" ([guid]::NewGuid().ToString()) '{"line_items":[]}'
Check "T07 update empty line_items -> 400 INVALID_PARAMS" ($empty.Status -eq 400 -and $empty.Body.Contains('"INVALID_PARAMS"') -and $empty.Body.Contains('$.line_items')) "$($empty.Status) $($empty.Body)"

$offline = Send "POST" "$BaseUrl/checkout_sessions/$id" ([guid]::NewGuid().ToString()) '{"line_items":[{"id":"P-4-STD","quantity":1}]}'
Check "T08 update offline sku -> 404 PRODUCT_NOT_FOUND" ($offline.Status -eq 404 -and $offline.Body.Contains('"PRODUCT_NOT_FOUND"')) "$($offline.Status) $($offline.Body)"

$cancel = Send "POST" "$BaseUrl/checkout_sessions/$id/cancel" ([guid]::NewGuid().ToString()) $null
Check "T09 cancel -> 200 canceled" ($cancel.Status -eq 200 -and $cancel.Body.Contains('"status":"canceled"')) "$($cancel.Status) $($cancel.Body)"
$canceled = $cancel.Body | ConvertFrom-Json
Check "T10 cancel appends system/info message seq=1" ($canceled.messages.Count -eq 1 -and $canceled.messages[0].seq -eq 1 -and $canceled.messages[0].role -eq "system" -and $canceled.messages[0].type -eq "info" -and $canceled.messages[0].content.Length -gt 0) "$($cancel.Body)"

$cancelAgain = Send "POST" "$BaseUrl/checkout_sessions/$id/cancel" ([guid]::NewGuid().ToString()) $null
Check "T11 cancel again -> 405 SESSION_NOT_CANCELABLE" ($cancelAgain.Status -eq 405 -and $cancelAgain.Body.Contains('"SESSION_NOT_CANCELABLE"')) "$($cancelAgain.Status) $($cancelAgain.Body)"

$updateAfterCancel = Send "POST" "$BaseUrl/checkout_sessions/$id" ([guid]::NewGuid().ToString()) '{"line_items":[{"id":"P-6-STD","quantity":1}]}'
Check "T12 update after cancel -> 400 INVALID_PARAMS" ($updateAfterCancel.Status -eq 400 -and $updateAfterCancel.Body.Contains('"INVALID_PARAMS"')) "$($updateAfterCancel.Status) $($updateAfterCancel.Body)"

$gotCanceled = Send "GET" "$BaseUrl/checkout_sessions/$id" $null $null
Check "T13 GET canceled session stays 200" ($gotCanceled.Status -eq 200 -and $gotCanceled.Body.Contains('"status":"canceled"')) "$($gotCanceled.Status)"

$noVersion = Send "POST" "$BaseUrl/checkout_sessions" ([guid]::NewGuid().ToString()) $createBody $true $false
Check "T14 missing API-Version -> 400 param=`$.headers.API-Version" ($noVersion.Status -eq 400 -and $noVersion.Body.Contains('$.headers.API-Version')) "$($noVersion.Status) $($noVersion.Body)"

$wk = Send "GET" "$BaseUrl/.well-known/acp.json" $null $null $false $false
$wkBody = $wk.Body | ConvertFrom-Json
Check "T15 discovery enables checkout + checkout_sessions" ($wk.Status -eq 200 -and ($wkBody.capabilities.services -contains "checkout") -and $wkBody.endpoints.checkout_sessions) "$($wk.Status) $($wk.Body)"

Write-Host ""
Write-Host "===== RESULT: PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
