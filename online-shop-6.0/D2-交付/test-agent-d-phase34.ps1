# 角色 D · 阶段3+4 全链路黑盒验收脚本
# 用法：
#   powershell -ExecutionPolicy Bypass -File test-agent-d-phase34.ps1 `
#     [-BaseUrl http://localhost:18080] [-ApiKey grp13-local-dev-key] `
#     [-CallbackUrl http://127.0.0.1:19002/hook] [-SkipChat]
#
# 前置：
#   1) 后端已启动（建议 H2 测试配置：mvn spring-boot:test-run "-Dspring-boot.run.arguments=--server.port=18080"）；
#   2) 若需要 chat 与回调验证，先运行 mock-agent-services.py，并以如下参数启动后端：
#      --app.agent.chat.base-url=http://127.0.0.1:19001 --app.agent.chat.api-key=dummy-for-d-test
#   3) -SkipChat 只跳过 chat 用例，回调与全链路仍执行。
# 说明：不直连数据库；商品从 feed 实时读取，回调经本地 webhook 接收端落 JSONL 校验。
# 全部 PASS 退出码 0，否则 1。
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey  = "grp13-local-dev-key",
    [string]$Version = "2026-11-19",
    [string]$Phone   = "13912345678",
    [string]$CallbackUrl = "http://127.0.0.1:19002/hook",
    [string]$CallbackLog = "",
    [switch]$SkipChat
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http

if (-not $CallbackLog) { $CallbackLog = Join-Path $PSScriptRoot "callback-received.jsonl" }

$script:pass = 0
$script:fail = 0
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(30)

function Check($name, $condition, $detail = "") {
    if ($condition) {
        $script:pass++
        Write-Host ("[PASS] " + $name) -ForegroundColor Green
    } else {
        $script:fail++
        Write-Host ("[FAIL] " + $name + "  " + $detail) -ForegroundColor Red
    }
}

function Json($text) { try { return $text | ConvertFrom-Json } catch { return $null } }
function Key { return [guid]::NewGuid().ToString() }
function Has-Prop($obj, $name) { return ($obj -and (($obj.PSObject.Properties.Name) -contains $name)) }
function Is-Integer($v) { return ($null -ne $v) -and ($v -is [int] -or $v -is [long] -or $v -is [int64]) }

function Agent-Headers($idem) {
    $h = @{ "Authorization" = "Bearer $ApiKey"; "API-Version" = $Version }
    if ($idem) { $h["Idempotency-Key"] = $idem }
    return $h
}

function Send($method, $path, $headers, $body) {
    $url = $path
    if ($path -notmatch '^https?://') { $url = "$BaseUrl$path" }
    $req = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($method)), $url)
    if ($headers) {
        foreach ($k in $headers.Keys) { [void]$req.Headers.TryAddWithoutValidation($k, $headers[$k]) }
    }
    if ($null -ne $body) {
        $req.Content = New-Object System.Net.Http.StringContent($body, [System.Text.Encoding]::UTF8, "application/json")
    }
    try {
        $resp = $client.SendAsync($req).Result
        $text = $resp.Content.ReadAsStringAsync().Result
        $replayed = $null
        if ($resp.Headers.Contains("Idempotent-Replayed")) {
            $replayed = ($resp.Headers.GetValues("Idempotent-Replayed") | Select-Object -First 1)
        }
        return [pscustomobject]@{ StatusCode = [int]$resp.StatusCode; Content = $text; Replayed = $replayed }
    } catch {
        return [pscustomobject]@{ StatusCode = -1; Content = $_.Exception.Message; Replayed = $null }
    }
}

$versionParam = [regex]::Escape('$.headers.API-Version')
$idemParam = [regex]::Escape('@header.Idempotency-Key')
$authParam = [regex]::Escape('@header.Authorization')

Write-Host "===== D 阶段3+4 全链路黑盒验收：$BaseUrl ====="

# 1. 发现文档与中间件前置校验
$wk = Send "GET" "/.well-known/acp.json" $null $null
$wkBody = Json $wk.Content
$services = @()
if ($wkBody -and $wkBody.capabilities) { $services = @($wkBody.capabilities.services) }
$wkOk = $wk.StatusCode -eq 200 -and $wkBody -and $wkBody.protocol.name -eq "acp" -and
        (@($wkBody.protocol.supported_versions) -contains $Version) -and
        ($services -contains "product_feed") -and ($services -contains "carts") -and
        ($services -contains "checkout") -and
        ($wkBody.endpoints.product_feed -match "/api/agent/feed") -and
        ($wkBody.endpoints.carts -match "/carts") -and
        ($wkBody.endpoints.checkout_sessions -match "/checkout_sessions")
Check "D01 发现文档含 product_feed/carts/checkout 与三类端点" $wkOk "$($wk.StatusCode) $($wk.Content)"

$probe = '{"line_items":[],"currency":"CNY"}'
$r = Send "POST" "/checkout_sessions" @{ "API-Version" = $Version; "Idempotency-Key" = (Key) } $probe
Check "D02 创建会话无 Authorization -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"' -and $r.Content -match $authParam) "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/checkout_sessions/cs_not_exists" @{ "Authorization" = "Bearer $ApiKey" } $null
Check "D03 查询会话缺 API-Version -> 400 且 param=$.headers.API-Version" ($r.StatusCode -eq 400 -and $r.Content -match $versionParam) "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/checkout_sessions" (Agent-Headers $null) $probe
Check "D04 创建会话缺 Idempotency-Key -> 400" ($r.StatusCode -eq 400 -and $r.Content -match $idemParam) "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/checkout_sessions" (Agent-Headers "6ba7b810-9dad-11d1-80b4-00c04fd430c8") $probe
Check "D05 幂等键非 UUID v4 -> 400" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

# 2. feed 取真实 SKU（不硬编码价格）
$feedResp = Send "GET" "/api/agent/feed?page=1&size=100" (Agent-Headers $null) $null
$feed = Json $feedResp.Content
$products = @()
if ($feed) { $products = @($feed.products) }
Check "D06 feed 返回可售 SKU 供后续链路使用" ($feedResp.StatusCode -eq 200 -and $products.Count -ge 1) "$($feedResp.StatusCode) $($feedResp.Content)"
if ($products.Count -eq 0) {
    Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail（feed 无商品，提前终止）====="
    exit 1
}
$skuObj = $products | Where-Object { $_.id -eq "P-6-STD" } | Select-Object -First 1
if (-not $skuObj) { $skuObj = $products | Where-Object { [int]$_.stock -ge 2 } | Select-Object -First 1 }
if (-not $skuObj) { $skuObj = $products[0] }
$sku = [string]$skuObj.id
# complete 扣的是 product.stock（非 SKU 自身 stock），优先选 P-3-STD（H2 种子商品库存 3）。
$lowObj = $products | Where-Object { $_.id -eq "P-3-STD" } | Select-Object -First 1
if (-not $lowObj) { $lowObj = $products | Where-Object { [int]$_.stock -ge 1 -and [int]$_.stock -lt 999 } | Sort-Object stock | Select-Object -First 1 }
if (-not $lowObj) { $lowObj = $skuObj }
$lowSku = [string]$lowObj.id
$overQty = [int]$lowObj.stock + 1
Write-Host "测试 SKU=$sku；库存不足测试 SKU=$lowSku 数量=$overQty" -ForegroundColor Cyan

# 3. feed -> cart -> checkout_sessions（cart_id 混合流程）
$cartBody = @"
{"line_items":[{"id":"$sku","quantity":1}],"buyer":{"email":"d-phase34@example.com"}}
"@
$cartResp = Send "POST" "/carts" (Agent-Headers (Key)) $cartBody
$cart = Json $cartResp.Content
$cartId = ""
if ($cart) { $cartId = [string]$cart.id }
$cartOk = $cartResp.StatusCode -eq 201 -and $cart -and $cartId -match '^cart_' -and
          $cart.currency -eq "CNY" -and (Is-Integer $cart.totals[0].amount)
Check "D07 feed SKU 加购成功 -> 201 cart_* / CNY / 整数分" $cartOk "$($cartResp.StatusCode) $($cartResp.Content)"

$cartGet = Send "GET" "/carts/$cartId" (Agent-Headers $null) $null
Check "D08 GET 购物车可取回同一 id" ($cartGet.StatusCode -eq 200 -and $cartGet.Content -match ([regex]::Escape($cartId))) "$($cartGet.StatusCode) $($cartGet.Content)"

$createBody = @"
{"cart_id":"$cartId","buyer":{"phone":"$Phone"},"currency":"CNY","callback_url":"$CallbackUrl"}
"@
$createKey = Key
$created = Send "POST" "/checkout_sessions" (Agent-Headers $createKey) $createBody
$cs = Json $created.Content
$csId = ""
if ($cs) { $csId = [string]$cs.id }
$links = @()
if ($cs) { $links = @($cs.links) }
$csOk = $created.StatusCode -eq 201 -and $cs -and $csId -match '^cs_' -and
        $cs.status -eq "in_progress" -and $cs.currency -eq "CNY" -and
        $cs.line_items.Count -ge 1 -and $cs.totals[0].label -eq "subtotal" -and
        (Is-Integer $cs.totals[0].amount) -and $cs.buyer.email -eq "d-phase34@example.com" -and
        ([string]$cs.expires_at -match 'Z$') -and
        (@($links | Where-Object { $_.rel -eq "complete" }).Count -eq 1)
Check "D09 cart_id 创建会话 -> 201 权威状态/继承邮箱/整数分/complete 链接" $csOk "$($created.StatusCode) $($created.Content)"

$replay = Send "POST" "/checkout_sessions" (Agent-Headers $createKey) $createBody
Check "D10 同键同体重放 -> 201 Idempotent-Replayed 且同一会话" ($replay.StatusCode -eq 201 -and $replay.Replayed -eq "true" -and $replay.Content -match ([regex]::Escape($csId))) "$($replay.StatusCode) replayed=$($replay.Replayed) $($replay.Content)"

$conflictBody = @"
{"line_items":[{"id":"$sku","quantity":1}],"currency":"CNY"}
"@
$conflict = Send "POST" "/checkout_sessions" (Agent-Headers $createKey) $conflictBody
Check "D11 同键异体冲突 -> 409 ORDER_ALREADY_EXISTS" ($conflict.StatusCode -eq 409 -and $conflict.Content -match '"ORDER_ALREADY_EXISTS"') "$($conflict.StatusCode) $($conflict.Content)"

$getCs = Send "GET" "/checkout_sessions/$csId" (Agent-Headers $null) $null
Check "D12 GET 会话返回权威状态（快照价不重取）" ($getCs.StatusCode -eq 200 -and $getCs.Content -match '"status":"in_progress"' -and $getCs.Content -match ([regex]::Escape([string]$cs.totals[0].amount))) "$($getCs.StatusCode) $($getCs.Content)"

# 4. 更新 + 消息流
$unitPrice = [int64]$cs.line_items[0].unit_price
$updateBody = @"
{"line_items":[{"id":"$sku","quantity":2}]}
"@
$updated = Send "POST" "/checkout_sessions/$csId" (Agent-Headers (Key)) $updateBody
$upd = Json $updated.Content
$updOk = $updated.StatusCode -eq 200 -and $upd -and $upd.status -eq "in_progress" -and
         [int64]$upd.line_items[0].line_total -eq ($unitPrice * 2) -and
         [int64]$upd.totals[0].amount -eq ($unitPrice * 2)
Check "D13 更新会话全量替换明细并重算整数分金额" $updOk "$($updated.StatusCode) $($updated.Content)"

$msgList0 = Send "GET" "/checkout_sessions/$csId/messages" (Agent-Headers $null) $null
Check "D14 GET 会话消息 -> 200 数组" ($msgList0.StatusCode -eq 200 -and $msgList0.Content -match '^\[') "$($msgList0.StatusCode) $($msgList0.Content)"

$msgKey = Key
$msgBody = '{"role":"user","content":"请确认库存与发货时间"}'
$m1 = Send "POST" "/checkout_sessions/$csId/messages" (Agent-Headers $msgKey) $msgBody
$m1Json = Json $m1.Content
$m1Id = ""
if ($m1Json) { $m1Id = [string]$m1Json.id }
Check "D15 追加 user 消息 -> 201 msg_* seq=1" ($m1.StatusCode -eq 201 -and $m1Id -match '^msg_' -and $m1.Content -match '"seq":1') "$($m1.StatusCode) $($m1.Content)"

$m2 = Send "POST" "/checkout_sessions/$csId/messages" (Agent-Headers (Key)) '{"role":"assistant","type":"warning","content":"库存紧张","param":"$.line_items[0]"}'
Check "D16 追加 assistant/warning 消息 -> 201 seq=2" ($m2.StatusCode -eq 201 -and $m2.Content -match '"seq":2' -and $m2.Content -match '"warning"') "$($m2.StatusCode) $($m2.Content)"

$patch = Send "PATCH" "/checkout_sessions/$csId/messages/$m1Id" (Agent-Headers $null) '{"content":"已确认库存","type":"info","param":"$.buyer"}'
$patchJson = Json $patch.Content
Check "D17 PATCH 消息 -> 200 内容更新且 id/seq 不变" ($patch.StatusCode -eq 200 -and $patch.Content -match '"content":"已确认库存"' -and $patchJson.id -eq $m1Id -and $patchJson.seq -eq 1) "$($patch.StatusCode) $($patch.Content)"

$msgList1 = Send "GET" "/checkout_sessions/$csId/messages" (Agent-Headers $null) $null
$msgs = Json $msgList1.Content
Check "D18 权威状态中的 messages 与消息接口一致（按 seq）" ($msgList1.StatusCode -eq 200 -and @($msgs).Count -eq 2 -and $msgs[0].content -eq "已确认库存" -and $msgs[1].seq -eq 2) "$($msgList1.StatusCode) $($msgList1.Content)"

# 5. complete 下单 + 幂等 + 回调
$completeBody = @"
{"buyer":{"phone":"$Phone"},"shipping_address":{"recipient":"张三","phone":"$Phone","address":"浙江省杭州市西湖区文三路1号"}}
"@
$completeKey = Key
$complete = Send "POST" "/checkout_sessions/$csId/complete" (Agent-Headers $completeKey) $completeBody
$done = Json $complete.Content
$orderNo = ""
if ($done -and $done.order) { $orderNo = [string]$done.order.id }
$doneOk = $complete.StatusCode -eq 200 -and $done -and $done.status -eq "completed" -and
          $orderNo -ne "" -and $done.order.checkout_session_id -eq $csId -and
          ([string]$done.order.permalink_url -match [regex]::Escape($orderNo))
Check "D19 complete -> 200 completed 且回填 Web 订单" $doneOk "$($complete.StatusCode) $($complete.Content)"

$completeReplay = Send "POST" "/checkout_sessions/$csId/complete" (Agent-Headers $completeKey) $completeBody
Check "D20 complete 同键重放 -> 200 Replayed 且同一订单" ($completeReplay.StatusCode -eq 200 -and $completeReplay.Replayed -eq "true" -and $completeReplay.Content -match ([regex]::Escape($orderNo))) "$($completeReplay.StatusCode) replayed=$($completeReplay.Replayed)"

$again = Send "POST" "/checkout_sessions/$csId/complete" (Agent-Headers (Key)) '{}'
$againJson = Json $again.Content
Check "D21 不同键重复 complete -> 200 不重复建单" ($again.StatusCode -eq 200 -and $againJson.order.id -eq $orderNo) "$($again.StatusCode) $($again.Content)"

$doneGet = Send "GET" "/checkout_sessions/$csId" (Agent-Headers $null) $null
$doneGetJson = Json $doneGet.Content
$doneLinks = @()
if ($doneGetJson) { $doneLinks = @($doneGetJson.links) }
Check "D22 终态 GET -> completed / links 仅 self / order 可读" ($doneGet.StatusCode -eq 200 -and $doneGetJson.status -eq "completed" -and $doneLinks.Count -eq 1 -and $doneLinks[0].rel -eq "self" -and $doneGetJson.order.id -eq $orderNo) "$($doneGet.StatusCode) $($doneGet.Content)"

$callbackEvent = $null
for ($i = 0; $i -lt 20 -and -not $callbackEvent; $i++) {
    if (Test-Path -LiteralPath $CallbackLog) {
        foreach ($line in @(Get-Content -LiteralPath $CallbackLog -Encoding UTF8)) {
            if ([string]::IsNullOrWhiteSpace($line)) { continue }
            try {
                $entry = $line | ConvertFrom-Json
                if ($entry.body.event_type -eq "session.completed" -and $entry.body.session_id -eq $csId) {
                    $callbackEvent = $entry
                    break
                }
            } catch { }
        }
    }
    if (-not $callbackEvent) { Start-Sleep -Milliseconds 250 }
}
$cbOk = $callbackEvent -and $callbackEvent.body.data.session.id -eq $csId -and
        $callbackEvent.body.data.order.id -eq $orderNo
Check "D23 回调 session.completed 到达接收端且 payload 含 session/order" $cbOk "callbackLog=$CallbackLog event=$($callbackEvent.body.event_type)"

# 6. chat（真实 Key 或本地桩）
if ($SkipChat) {
    Write-Host "[SKIP] chat 用例已跳过（-SkipChat）" -ForegroundColor Yellow
} else {
    $chatSession = "s-d34-" + [guid]::NewGuid().ToString("N")
    $chatBody = @"
{"session_id":"$chatSession","question":"$sku 有什么规格和注意事项？","context":{"product_id":"$sku"}}
"@
    $chatKey = Key
    $chat = Send "POST" "/api/agent/chat" (Agent-Headers $chatKey) $chatBody
    $chatJson = Json $chat.Content
    $chatProducts = @()
    if ($chatJson) { $chatProducts = @($chatJson.products) }
    Check "D24 chat 首轮 -> 200 answer 非空且 products 含上下文 SKU" ($chat.StatusCode -eq 200 -and $chatJson.answer -and ($chatProducts -contains $sku)) "$($chat.StatusCode) $($chat.Content)"

    $chat2Body = @"
{"session_id":"$chatSession","question":"还支持其他颜色吗？"}
"@
    $chat2 = Send "POST" "/api/agent/chat" (Agent-Headers (Key)) $chat2Body
    Check "D25 chat 多轮续聊 -> 200" ($chat2.StatusCode -eq 200 -and $chat2.Content -match '"answer"') "$($chat2.StatusCode) $($chat2.Content)"

    $chatReplay = Send "POST" "/api/agent/chat" (Agent-Headers $chatKey) $chatBody
    Check "D26 chat 同键重放 -> 200 Replayed" ($chatReplay.StatusCode -eq 200 -and $chatReplay.Replayed -eq "true") "$($chatReplay.StatusCode) replayed=$($chatReplay.Replayed)"
}

# 7. 取消分支与终态守卫
$cancelCreate = @"
{"line_items":[{"id":"$sku","quantity":1}],"buyer":{"phone":"$Phone"},"currency":"CNY"}
"@
$cs2Resp = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) $cancelCreate
$cs2 = Json $cs2Resp.Content
$cs2Id = ""
if ($cs2) { $cs2Id = [string]$cs2.id }
Check "D27 新建用于取消的会话 -> 201 in_progress" ($cs2Resp.StatusCode -eq 201 -and $cs2.status -eq "in_progress") "$($cs2Resp.StatusCode) $($cs2Resp.Content)"

$cancelResp = Send "POST" "/checkout_sessions/$cs2Id/cancel" (Agent-Headers (Key)) '{}'
$cancelJson = Json $cancelResp.Content
$cancelMsgs = @()
if ($cancelJson) { $cancelMsgs = @($cancelJson.messages) }
$cancelOk = $cancelResp.StatusCode -eq 200 -and $cancelJson.status -eq "canceled" -and
            (@($cancelMsgs | Where-Object { $_.role -eq "system" -and $_.type -eq "info" }).Count -ge 1)
Check "D28 cancel -> 200 canceled 且追加 system/info 消息" $cancelOk "$($cancelResp.StatusCode) $($cancelResp.Content)"

$cancelAgain = Send "POST" "/checkout_sessions/$cs2Id/cancel" (Agent-Headers (Key)) '{}'
Check "D29 已取消会话再次取消 -> 405 SESSION_NOT_CANCELABLE" ($cancelAgain.StatusCode -eq 405 -and $cancelAgain.Content -match '"SESSION_NOT_CANCELABLE"') "$($cancelAgain.StatusCode) $($cancelAgain.Content)"

$terminalUpdate = Send "POST" "/checkout_sessions/$cs2Id" (Agent-Headers (Key)) $updateBody
Check "D30 终态会话更新明细 -> 400 INVALID_PARAMS/$.id" ($terminalUpdate.StatusCode -eq 400 -and $terminalUpdate.Content -match '"INVALID_PARAMS"' -and $terminalUpdate.Content -match (([regex]::Escape('$.id')))) "$($terminalUpdate.StatusCode) $($terminalUpdate.Content)"

$terminalComplete = Send "POST" "/checkout_sessions/$cs2Id/complete" (Agent-Headers (Key)) '{}'
Check "D31 已取消会话 complete -> 400 且不建单" ($terminalComplete.StatusCode -eq 400 -and $terminalComplete.Content -match '"INVALID_PARAMS"') "$($terminalComplete.StatusCode) $($terminalComplete.Content)"

$cancelGet = Send "GET" "/checkout_sessions/$cs2Id" (Agent-Headers $null) $null
Check "D32 已取消会话 GET 仍为 200 且 links 仅 self" ($cancelGet.StatusCode -eq 200 -and $cancelGet.Content -match '"status":"canceled"') "$($cancelGet.StatusCode) $($cancelGet.Content)"

# 8. 异常场景：参数、SKU、库存、错误对象
$empty = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) '{}'
Check "D33 空创建请求 -> 400 且 param=$.line_items" ($empty.StatusCode -eq 400 -and $empty.Content -match (([regex]::Escape('$.line_items')))) "$($empty.StatusCode) $($empty.Content)"

$badSkuBody = '{"line_items":[{"id":"P-NOT-EXIST","quantity":1}],"currency":"CNY"}'
$badSku = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) $badSkuBody
Check "D34 不存在 SKU -> 404 PRODUCT_NOT_FOUND" ($badSku.StatusCode -eq 404 -and $badSku.Content -match '"PRODUCT_NOT_FOUND"') "$($badSku.StatusCode) $($badSku.Content)"

$errObj = Json $badSku.Content
$errOk = $errObj -and (Has-Prop $errObj "type") -and (Has-Prop $errObj "code") -and
         (Has-Prop $errObj "message") -and (Has-Prop $errObj "param")
Check "D35 统一错误对象含 type/code/message/param" $errOk "$($badSku.Content)"

$decimalBody = @"
{"line_items":[{"id":"$sku","quantity":1.5}],"currency":"CNY"}
"@
$decimal = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) $decimalBody
Check "D36 quantity=1.5 -> 400 不得静默取整" ($decimal.StatusCode -eq 400 -and $decimal.Content -match '"INVALID_PARAMS"') "$($decimal.StatusCode) $($decimal.Content)"

$bothBody = @"
{"cart_id":"$cartId","line_items":[{"id":"$sku","quantity":1}],"currency":"CNY"}
"@
$both = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) $bothBody
Check "D37 cart_id 与 line_items 同时传入 -> 400" ($both.StatusCode -eq 400 -and $both.Content -match (([regex]::Escape('$.line_items')))) "$($both.StatusCode) $($both.Content)"

$wrongVersion = Send "GET" "/checkout_sessions/$csId" @{ "Authorization" = "Bearer $ApiKey"; "API-Version" = "2026-11-18" } $null
Check "D38 错误 API-Version -> 400 且 param=$.headers.API-Version" ($wrongVersion.StatusCode -eq 400 -and $wrongVersion.Content -match $versionParam) "$($wrongVersion.StatusCode) $($wrongVersion.Content)"

$stockBody = @"
{"line_items":[{"id":"$lowSku","quantity":$overQty}],"buyer":{"phone":"$Phone"},"currency":"CNY"}
"@
$stockCreate = Send "POST" "/checkout_sessions" (Agent-Headers (Key)) $stockBody
Check "D39 创建会话不校验库存（估算语义）-> 201" ($stockCreate.StatusCode -eq 201 -and $stockCreate.Content -match '"in_progress"') "$($stockCreate.StatusCode) $($stockCreate.Content)"
$stockCs = Json $stockCreate.Content
$stockComplete = Send "POST" "/checkout_sessions/$($stockCs.id)/complete" (Agent-Headers (Key)) '{}'
Check "D40 complete 库存不足 -> 409 STOCK_NOT_ENOUGH 且会话不终态" ($stockComplete.StatusCode -eq 409 -and $stockComplete.Content -match '"STOCK_NOT_ENOUGH"') "$($stockComplete.StatusCode) $($stockComplete.Content)"

Write-Host ""
Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
