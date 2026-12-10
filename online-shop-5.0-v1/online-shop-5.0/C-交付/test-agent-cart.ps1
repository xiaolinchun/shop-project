# C 部分自测脚本 · 阶段二（购物车 CART 4 接口）
# 用法：
#   powershell -ExecutionPolicy Bypass -File test-agent-cart.ps1 `
#     [-BaseUrl http://localhost:8080] [-ApiKey grp13-local-dev-key] [-SkuId P-1-256G-BK] [-SkuId2 P-5-STD]
#
# 说明：
#   * 用 HttpClient，兼容 Windows PowerShell 5.1 / PowerShell 7+；
#   * 不依赖数据库直连：先调 feed 取真实在售 SKU 与价格，再验证 cart；
#   * 覆盖：鉴权 / 版本头 / 幂等、创建(201)、查询、全量替换、取消、404 边界、
#           数量与邮箱校验、不可售商品整单失败、幂等重放、发现文档；
#   * 全部 PASS 时退出码 0，否则 1。
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey  = "grp13-local-dev-key",
    [string]$Version = "2026-11-19",
    [string]$SkuId   = "",
    [string]$SkuId2  = ""
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http

$script:pass = 0
$script:fail = 0
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(20)

function Check($name, $condition, $detail = "") {
    if ($condition) {
        $script:pass++
        Write-Host ("[PASS] " + $name) -ForegroundColor Green
    } else {
        $script:fail++
        Write-Host ("[FAIL] " + $name + "  " + $detail) -ForegroundColor Red
    }
}

function To-JsonObj($text) {
    try { return $text | ConvertFrom-Json } catch { return $null }
}

function To-JsonText($obj) {
    return ($obj | ConvertTo-Json -Compress -Depth 6)
}

function Agent-Headers($key, $version) {
    $h = @{}
    if ($null -ne $key)     { $h["Authorization"] = "Bearer $key" }
    if ($null -ne $version) { $h["API-Version"]   = $version }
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

function New-Key { return [guid]::NewGuid().ToString() }

$auth     = Agent-Headers $ApiKey $Version
$authOnly = Agent-Headers $ApiKey $null

Write-Host "===== 阶段二购物车自测：$BaseUrl ====="

# ---------- 中间件复用 ----------
$r = Send "GET" "/carts/cart_x" (Agent-Headers $null $Version) $null
Check "T01 无 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/cart_x" (Agent-Headers "wrong-key" $Version) $null
Check "T02 错误 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/cart_x" $authOnly $null
Check "T03 缺版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" $auth "{}"
Check "T04 POST 缺 Idempotency-Key -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '@header.Idempotency-Key') "$($r.StatusCode) $($r.Content)"

# ---------- 取一个真实在售 SKU ----------
$feedResp = Send "GET" "/api/agent/feed?page=1&size=10" $auth $null
$feed = To-JsonObj $feedResp.Content
if (-not $feed -or $feed.products.Count -eq 0) {
    Check "预置：feed 可取到在售商品" $false "$($feedResp.StatusCode) $($feedResp.Content)"
    Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
    exit 1
}
$priceMap = @{}
foreach ($p in $feed.products) { $priceMap[[string]$p.id] = [int64]$p.price }

if ([string]::IsNullOrWhiteSpace($SkuId))  { $SkuId  = [string]$feed.products[0].id }
if ([string]::IsNullOrWhiteSpace($SkuId2)) {
    if ($feed.products.Count -gt 1) { $SkuId2 = [string]$feed.products[1].id } else { $SkuId2 = $SkuId }
}
$priceA = $null
$priceB = $null
if ($priceMap.ContainsKey($SkuId))  { $priceA = $priceMap[$SkuId] }
if ($priceMap.ContainsKey($SkuId2)) { $priceB = $priceMap[$SkuId2] }
Write-Host "使用 SKU：$SkuId（$priceA 分） / $SkuId2（$priceB 分）"

# ---------- 创建 ----------
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{})
$empty = To-JsonObj $r.Content
$emptyOk = $r.StatusCode -eq 201 -and $empty -and $empty.id -match '^cart_' -and
           $empty.currency -eq "CNY" -and @($empty.line_items).Count -eq 0 -and
           [int64](@($empty.totals)[1].amount) -eq 0 -and $empty.expires_at -match 'Z$'
Check "T05 创建空车 -> 201 且 id/currency/totals/expires_at 正确" $emptyOk "$($r.StatusCode) $($r.Content)"

$createKey = New-Key
$createBody = To-JsonText @{
    line_items = @(@{ id = $SkuId; quantity = 2 })
    buyer      = @{ email = "cart-selftest@example.com" }
}
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $createKey }) $createBody
$cart = To-JsonObj $r.Content
$line = $null
if ($cart -and @($cart.line_items).Count -eq 1) { $line = @($cart.line_items)[0] }
Check "T06 创建含行购物车 -> 201 且行结构完整" ($r.StatusCode -eq 201 -and $line -and $line.id -match '^li_' -and $line.item.id -eq $SkuId -and $line.quantity -eq 2 -and $cart.buyer.email -eq "cart-selftest@example.com") "$($r.StatusCode) $($r.Content)"

$unit = $null
if ($line) { $unit = [int64]$line.item.unit_amount }
Check "T07 unit_amount 为非负整数（分），与 feed 当前价一致" ($null -ne $unit -and $unit -ge 0 -and ($null -eq $priceA -or $unit -eq $priceA)) "cart=$unit feed=$priceA"

$lineTotal = $null
if ($line) { $lineTotal = [int64](@($line.totals)[0].amount) }
Check "T08 行小计=单价×数量，总价=小计" ($null -ne $unit -and $lineTotal -eq ($unit * 2) -and [int64](@($cart.totals)[0].amount) -eq $lineTotal -and [int64](@($cart.totals)[1].amount) -eq $lineTotal) "unit=$unit line=$lineTotal"

$cartId = $null
if ($cart) { $cartId = [string]$cart.id }

# ---------- 查询 ----------
$r = Send "GET" "/carts/$cartId" $auth $null
$got = To-JsonObj $r.Content
Check "T09 GET 已创建购物车 -> 200 且 id 一致" ($r.StatusCode -eq 200 -and $got -and $got.id -eq $cartId) "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/cart_not_exist_123" $auth $null
Check "T10 GET 不存在 -> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

# ---------- 参数校验 ----------
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $SkuId; quantity = 0 }) })
Check "T11 quantity=0 -> 400 且 param 定位 $.line_items[0].quantity" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.line_items\[0\]\.quantity') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $SkuId; quantity = 1000 }) })
Check "T12 quantity=1000 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = "P-000-NOT-EXIST"; quantity = 1 }) })
Check "T13 不存在 SKU -> 404 PRODUCT_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"PRODUCT_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $SkuId; quantity = 1 }, @{ id = $SkuId; quantity = 2 }) })
Check "T14 重复 SKU -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(); buyer = @{ email = "bad-email" } })
Check "T15 buyer.email 非法 -> 400 且 param=$.buyer.email" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.buyer\.email') "$($r.StatusCode) $($r.Content)"

# ---------- 全量替换 ----------
$r = Send "PUT" "/carts/$cartId" $auth (To-JsonText @{ line_items = @(@{ id = $SkuId2; quantity = 3 }) })
$put = To-JsonObj $r.Content
$putLine = $null
if ($put -and @($put.line_items).Count -eq 1) { $putLine = @($put.line_items)[0] }
$putOk = ($r.StatusCode -eq 200) -and ($null -ne $putLine) -and $putLine.item.id -eq $SkuId2 -and $putLine.quantity -eq 3
if ($putOk -and $null -ne $priceB) { $putOk = ([int64](@($putLine.totals)[0].amount) -eq ($priceB * 3)) }
Check "T16 PUT 全量替换 -> 200 且旧行被替换、合计重算" $putOk "$($r.StatusCode) $($r.Content)"

$r = Send "PUT" "/carts/cart_not_exist_123" $auth (To-JsonText @{ line_items = @(@{ id = $SkuId; quantity = 1 }) })
Check "T17 PUT 不存在购物车 -> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "PUT" "/carts/$cartId" $auth (To-JsonText @{ line_items = @(@{ id = "P-000-NOT-EXIST"; quantity = 1 }) })
$afterFail = Send "GET" "/carts/$cartId" $auth $null
$afterBody = To-JsonObj $afterFail.Content
$kept = $afterBody -and @($afterBody.line_items).Count -eq 1 -and @($afterBody.line_items)[0].item.id -eq $SkuId2
Check "T18 PUT 含不可售 SKU -> 404 且原购物车不变" ($r.StatusCode -eq 404 -and $kept) "$($r.StatusCode) kept=$kept"

# ---------- 取消 ----------
$r = Send "POST" "/carts/$cartId/cancel" ($auth + @{ "Idempotency-Key" = (New-Key) }) $null
$cancel = To-JsonObj $r.Content
Check "T19 取消 -> 200 返回取消前最终状态" ($r.StatusCode -eq 200 -and $cancel -and $cancel.id -eq $cartId -and @($cancel.line_items).Count -eq 1) "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/$cartId" $auth $null
Check "T20 取消后 GET -> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts/$cartId/cancel" ($auth + @{ "Idempotency-Key" = (New-Key) }) $null
Check "T21 已取消再取消（新幂等键）-> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

# ---------- 幂等重放 ----------
$replayKey = New-Key
$replayBody = To-JsonText @{ line_items = @(@{ id = $SkuId; quantity = 1 }) }
$first  = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $replayKey }) $replayBody
$second = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $replayKey }) $replayBody
Check "T22 同幂等键重放 -> 201 相同响应 + Idempotent-Replayed" ($second.StatusCode -eq 201 -and $second.Replayed -eq "true" -and $second.Content -eq $first.Content) "status=$($second.StatusCode) replayed=$($second.Replayed)"

$replayCart = To-JsonObj $first.Content
$replayCancelKey = New-Key
$c1 = Send "POST" "/carts/$($replayCart.id)/cancel" ($auth + @{ "Idempotency-Key" = $replayCancelKey }) $null
$c2 = Send "POST" "/carts/$($replayCart.id)/cancel" ($auth + @{ "Idempotency-Key" = $replayCancelKey }) $null
Check "T23 取消重放 -> 200 相同响应 + Idempotent-Replayed" ($c2.StatusCode -eq 200 -and $c2.Replayed -eq "true" -and $c2.Content -eq $c1.Content) "status=$($c2.StatusCode) replayed=$($c2.Replayed)"

# ---------- 发现文档与错误结构 ----------
$wk = Send "GET" "/.well-known/acp.json" $null $null
$wkBody = To-JsonObj $wk.Content
$wkOk = $wk.StatusCode -eq 200 -and $wkBody -and
        ($wkBody.capabilities.services -contains "carts") -and
        ($wkBody.endpoints.carts -match "/carts")
Check "T24 发现文档声明 carts 能力与端点" $wkOk "$($wk.StatusCode) $($wk.Content)"

$errResp = Send "GET" "/carts/cart_not_exist_123" $auth $null
$err = To-JsonObj $errResp.Content
$errOk = $err -and $err.type -and $err.code -and $err.message -and ($null -ne $err.param) -and
         (@("invalid_request", "request_not_idempotent", "processing_error") -contains $err.type)
Check "T25 错误对象含 type/code/message/param 且 type 合法" $errOk $errResp.Content

Write-Host ""
Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
