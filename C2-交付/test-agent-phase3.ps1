# C 阶段三 smoke test: create session -> complete -> get -> repeated complete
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

function Send($method, $url, $idem, $body) {
    $req = New-Object System.Net.Http.HttpRequestMessage($method, $url)
    [void]$req.Headers.TryAddWithoutValidation("Authorization", "Bearer $ApiKey")
    [void]$req.Headers.TryAddWithoutValidation("API-Version", $version)
    if ($idem) { [void]$req.Headers.TryAddWithoutValidation("Idempotency-Key", $idem) }
    if ($body) { $req.Content = New-Object System.Net.Http.StringContent($body, [Text.Encoding]::UTF8, "application/json") }
    $resp = $client.SendAsync($req).Result
    return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $resp.Content.ReadAsStringAsync().Result }
}

Write-Host "===== C phase3 smoke test: $BaseUrl ====="
$createBody = '{"buyer":{"id":"buyer-01","name":"tester","email":"buyer01@example.com","phone":"13912345678"},"line_items":[{"id":"P-6-STD","quantity":1}],"currency":"CNY"}'
$created = Send "POST" "$BaseUrl/checkout_sessions" ([guid]::NewGuid().ToString()) $createBody
Check "T01 create session -> 201" ($created.Status -eq 201) "$($created.Status) $($created.Body)"
$session = $created.Body | ConvertFrom-Json
$id = $session.id

$completed = Send "POST" "$BaseUrl/checkout_sessions/$id/complete" ([guid]::NewGuid().ToString()) '{}'
Check "T02 complete -> 200 completed" ($completed.Status -eq 200 -and $completed.Body -match '"status":"completed"') "$($completed.Status) $($completed.Body)"
$done = $completed.Body | ConvertFrom-Json
Check "T03 order filled" ($done.order -and $done.order.id -and $done.order.checkout_session_id -eq $id) $completed.Body

$got = Send "GET" "$BaseUrl/checkout_sessions/$id" $null $null
Check "T04 GET keeps order" ($got.Status -eq 200 -and $got.Body -match '"status":"completed"' -and $got.Body -match '"order"') "$($got.Status)"

$again = Send "POST" "$BaseUrl/checkout_sessions/$id/complete" ([guid]::NewGuid().ToString()) '{}'
$againBody = $again.Body | ConvertFrom-Json
Check "T05 repeated complete keeps same order" ($again.Status -eq 200 -and $againBody.order.id -eq $done.order.id) "$($again.Status) $($again.Body)"

Write-Host ""
Write-Host "===== RESULT: PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
