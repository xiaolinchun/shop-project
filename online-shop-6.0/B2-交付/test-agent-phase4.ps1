# B phase4 smoke test: checkout messages flow + merchant agent chat (DeepSeek)
# Usage:
#   powershell -ExecutionPolicy Bypass -File test-agent-phase4.ps1 [-BaseUrl http://localhost:8080] [-ApiKey grp13-local-dev-key] [-SkipChat]
# NOTE:
#   * chat checks call the real DeepSeek model; inject DEEPSEEK_API_KEY before starting the backend.
#   * use -SkipChat to verify only the messages flow without a model key.
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey = "grp13-local-dev-key",
    [switch]$SkipChat
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
$script:pass = 0; $script:fail = 0
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(30)
$version = "2026-11-19"

function Check($name, $condition, $detail = "") {
    if ($condition) { $script:pass++; Write-Host ("[PASS] " + $name) -ForegroundColor Green }
    else { $script:fail++; Write-Host ("[FAIL] " + $name + "  " + $detail) -ForegroundColor Red }
}

function Send($method, $url, $idem, $body) {
    $req = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($method)), $url)
    [void]$req.Headers.TryAddWithoutValidation("Authorization", "Bearer $ApiKey")
    [void]$req.Headers.TryAddWithoutValidation("API-Version", $version)
    if ($idem) { [void]$req.Headers.TryAddWithoutValidation("Idempotency-Key", $idem) }
    if ($body) { $req.Content = New-Object System.Net.Http.StringContent($body, [Text.Encoding]::UTF8, "application/json") }
    $resp = $client.SendAsync($req).Result
    $replayed = $null
    if ($resp.Headers.Contains("Idempotent-Replayed")) {
        $replayed = ($resp.Headers.GetValues("Idempotent-Replayed") -join ",")
    }
    return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $resp.Content.ReadAsStringAsync().Result; Replayed = $replayed }
}

Write-Host "===== B phase4 smoke test (messages/chat): $BaseUrl ====="
$createBody = '{"buyer":{"id":"buyer-01","name":"tester","email":"buyer01@example.com"},"line_items":[{"id":"P-6-STD","quantity":1}],"currency":"CNY"}'
$created = Send "POST" "$BaseUrl/checkout_sessions" ([guid]::NewGuid().ToString()) $createBody
Check "T01 create session -> 201" ($created.Status -eq 201) "$($created.Status) $($created.Body)"
$sid = ($created.Body | ConvertFrom-Json).id

$msgKey = [guid]::NewGuid().ToString()
$msgBody = '{"role":"user","content":"hello from b2 smoke"}'
$m1 = Send "POST" "$BaseUrl/checkout_sessions/$sid/messages" $msgKey $msgBody
Check "T02 append user message -> 201 seq=1" ($m1.Status -eq 201 -and $m1.Body.Contains('"seq":1')) "$($m1.Status) $($m1.Body)"
$firstMsgId = ($m1.Body | ConvertFrom-Json).id

$m2 = Send "POST" "$BaseUrl/checkout_sessions/$sid/messages" ([guid]::NewGuid().ToString()) '{"role":"assistant","type":"warning","content":"limited stock","param":"$.line_items[0]"}'
Check "T03 append assistant warning -> 201 seq=2" ($m2.Status -eq 201 -and $m2.Body.Contains('"seq":2') -and $m2.Body.Contains('"warning"')) "$($m2.Status) $($m2.Body)"

$list = Send "GET" "$BaseUrl/checkout_sessions/$sid/messages" $null $null
$listBody = $list.Body | ConvertFrom-Json
Check "T04 list messages -> 2 ordered by seq" ($list.Status -eq 200 -and $listBody.Count -eq 2 -and $listBody[0].seq -eq 1 -and $listBody[1].seq -eq 2) "$($list.Status) $($list.Body)"

$patched = Send "PATCH" "$BaseUrl/checkout_sessions/$sid/messages/$firstMsgId" $null '{"content":"updated content","type":"info","param":"$.buyer"}'
Check "T05 patch message -> 200 content updated" ($patched.Status -eq 200 -and $patched.Body.Contains('"content":"updated content"') -and $patched.Body.Contains('"param":"$.buyer"')) "$($patched.Status) $($patched.Body)"

$got = Send "GET" "$BaseUrl/checkout_sessions/$sid" $null $null
$gotBody = $got.Body | ConvertFrom-Json
Check "T06 session messages reflect patch" ($got.Status -eq 200 -and $gotBody.messages.Count -eq 2 -and $gotBody.messages[0].content -eq "updated content") "$($got.Status) $($got.Body)"

$replay = Send "POST" "$BaseUrl/checkout_sessions/$sid/messages" $msgKey $msgBody
$list2 = (Send "GET" "$BaseUrl/checkout_sessions/$sid/messages" $null $null).Body | ConvertFrom-Json
Check "T07 message replay -> Idempotent-Replayed, no duplicate" ($replay.Status -eq 201 -and $replay.Replayed -eq "true" -and $list2.Count -eq 2) "$($replay.Status) replayed=$($replay.Replayed)"

$missing = Send "GET" "$BaseUrl/checkout_sessions/cs_not_exists/messages" $null $null
Check "T08 list missing session -> 404 SESSION_NOT_FOUND" ($missing.Status -eq 404 -and $missing.Body.Contains('"SESSION_NOT_FOUND"')) "$($missing.Status) $($missing.Body)"

if ($SkipChat) {
    Write-Host "[SKIP] chat checks skipped (-SkipChat)" -ForegroundColor Yellow
} else {
    $chatKey = [guid]::NewGuid().ToString()
    $chatBody = '{"session_id":"s-b2-smoke","question":"What are the features of this product?","context":{"product_id":"P-6-STD"}}'
    $chat = Send "POST" "$BaseUrl/api/agent/chat" $chatKey $chatBody
    $chatJson = $null
    try { $chatJson = $chat.Body | ConvertFrom-Json } catch {}
    Check "T09 chat -> 200 with answer and products array" ($chat.Status -eq 200 -and $chatJson -and $chatJson.answer -and $chatJson.answer.Length -gt 0 -and $null -ne $chatJson.products) "$($chat.Status) $($chat.Body)"
    if ($chat.Status -eq 500) { Write-Host "NOTE: chat returned 500; check DEEPSEEK_API_KEY injection." -ForegroundColor Yellow }

    $chat2 = Send "POST" "$BaseUrl/api/agent/chat" ([guid]::NewGuid().ToString()) '{"session_id":"s-b2-smoke","question":"Does it support noise cancelling?"}'
    Check "T10 chat second turn -> 200" ($chat2.Status -eq 200 -and $chat2.Body.Contains('"answer"')) "$($chat2.Status) $($chat2.Body)"

    $chatReplay = Send "POST" "$BaseUrl/api/agent/chat" $chatKey $chatBody
    Check "T11 chat replay -> Idempotent-Replayed" ($chatReplay.Status -eq 200 -and $chatReplay.Replayed -eq "true") "$($chatReplay.Status) replayed=$($chatReplay.Replayed)"
}

Write-Host ""
Write-Host "===== RESULT: PASS $script:pass / FAIL $script:fail ====="
Write-Host "NOTE: verify agent_chat_message rows with the SQL in phase4 curl doc."
if ($script:fail -gt 0) { exit 1 }
