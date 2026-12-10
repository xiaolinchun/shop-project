# 成员 D · 整体测试脚本（阶段一 feed + 阶段二 cart）
# 用法：
#   powershell -ExecutionPolicy Bypass -File test-agent-d.ps1 `
#     [-BaseUrl http://localhost:8080] [-ApiKey grp13-local-dev-key] [-Version 2026-11-19]
#
# 说明：
#   * 用 HttpClient，兼容 Windows PowerShell 5.1 / PowerShell 7+；
#   * 不依赖数据库直连：先调 feed 取真实在售 SKU 与价格，再验证 cart；
#   * 覆盖：鉴权 / 版本头 / 分页 / SKU 变体 / 幂等（重放 + 同键异体 409）/
#           加购改量 / 清空行 / 清空邮箱 / 取消 / 错误对象 / 发现文档；
#   * 全部 PASS 时退出码 0，否则 1。
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey  = "grp13-local-dev-key",
    [string]$Version = "2026-11-19"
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
function Is-Integer($v) { return ($null -ne $v) -and ($v -is [int] -or $v -is [long] -or $v -is [int64]) }
function Has-Prop($obj, $name) { return ($obj -and (($obj.PSObject.Properties.Name) -contains $name)) }

$auth     = Agent-Headers $ApiKey $Version
$authOnly = Agent-Headers $ApiKey $null

Write-Host "===== D 整体测试（feed + cart）：$BaseUrl ====="

# ============================================================
# 一、feed 鉴权 / 版本头
# ============================================================
$r = Send "GET" "/api/agent/feed" (Agent-Headers $null $Version) $null
Check "T01 feed 无 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"' -and $r.Content -match '@header.Authorization') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed" (Agent-Headers "wrong-key" $Version) $null
Check "T02 feed 错误 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed" $authOnly $null
Check "T03 feed 缺版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '@header.API-Version') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed" (Agent-Headers $ApiKey "2026-11-18") $null
Check "T04 feed 错误版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '@header.API-Version') "$($r.StatusCode) $($r.Content)"

# ============================================================
# 二、feed 分页与字段契约
# ============================================================
$r = Send "GET" "/api/agent/feed?page=1&size=100" $auth $null
$feed = To-JsonObj $r.Content
$feedOk = $r.StatusCode -eq 200 -and $feed -and (Has-Prop $feed "page") -and (Has-Prop $feed "size") -and (Has-Prop $feed "total") -and (Has-Prop $feed "products")
Check "T05 feed 200 且外层为 {page,size,total,products}" $feedOk "$($r.StatusCode) $($r.Content)"

if (-not $feed -or @($feed.products).Count -eq 0) {
    Check "T06 feed 至少返回 1 个可售 SKU（后续用例前置）" $false "$($r.StatusCode) $($r.Content)"
    Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
    exit 1
}
$products = @($feed.products)
Check "T06 feed 至少返回 1 个可售 SKU" ($products.Count -ge 1) "count=$($products.Count)"

$badField = $null
foreach ($p in $products) {
    if ([string]::IsNullOrWhiteSpace([string]$p.id) -or [string]::IsNullOrWhiteSpace([string]$p.name)) { $badField = "id/name 缺失"; break }
    if (-not (Is-Integer $p.price) -or [int64]$p.price -lt 0) { $badField = "price 非非负整数"; break }
    if (-not (Is-Integer $p.stock) -or [int64]$p.stock -lt 0) { $badField = "stock 非非负整数"; break }
    if (-not ($p.images -is [System.Array])) { $badField = "images 非数组"; break }
    if ($null -eq $p.attributes -or $p.attributes -is [System.Array]) { $badField = "attributes 非对象"; break }
    if ([string]$p.created_at -notmatch 'Z$' -or [string]$p.updated_at -notmatch 'Z$') { $badField = "时间非 UTC"; break }
    if ([string]$p.description -match '<[^>]+>') { $badField = "description 含 HTML"; break }
}
Check "T07 每条商品 id/name/price/stock/images/attributes/时间/描述 合规" ($null -eq $badField) $badField

$internalLeak = $null
foreach ($p in $products) {
    foreach ($f in @("book_stock", "spu_status", "sku_status", "product_id", "category_id", "published_at")) {
        if (Has-Prop $p $f) { $internalLeak = $f; break }
    }
    if ($internalLeak) { break }
}
Check "T08 内部字段不下发" ($null -eq $internalLeak) "leak=$internalLeak"

$ids = @($products | ForEach-Object { [string]$_.id })
$uniqueIds = @($ids | Sort-Object -Unique)
Check "T09 商品 id 全局唯一且数量等于 total" ($uniqueIds.Count -eq $ids.Count -and $ids.Count -eq [int]$feed.total) "ids=$($ids.Count) unique=$($uniqueIds.Count) total=$($feed.total)"

$variantIds = @($ids | Where-Object { $_ -match '^P-1-' })
if ($variantIds.Count -ge 2) {
    $variantPrices = @($products | Where-Object { $_.id -match '^P-1-' } | ForEach-Object { [int64]$_.price })
    $variantAttrs = @($products | Where-Object { $_.id -match '^P-1-' } | ForEach-Object { $_ })
    $attrsOk = $true
    foreach ($v in $variantAttrs) {
        if ($null -eq $v.attributes -or @($v.attributes.PSObject.Properties).Count -eq 0) { $attrsOk = $false }
    }
    Check "T10 SKU 变体拆分为独立 id，各自带价格与 attributes" ($variantIds.Count -ge 2 -and $attrsOk) "variants=$($variantIds -join ',') prices=$($variantPrices -join ',')"
} else {
    Check "T10 SKU 变体拆分为独立 id（当前数据集无 P-1-* 多变体，跳过）" $true "skip"
}

$sale = $products | Where-Object { $_.id -eq "P-6-SALE" } | Select-Object -First 1
$std  = $products | Where-Object { $_.id -eq "P-6-STD" }  | Select-Object -First 1
if ($sale -and $std) {
    Check "T11 活动价优先：P-6-SALE 单价低于 P-6-STD" ([int64]$sale.price -lt [int64]$std.price) "sale=$($sale.price) std=$($std.price)"
} else {
    Check "T11 活动价优先（当前数据集无 P-6-SALE/P-6-STD，跳过）" $true "skip"
}

$offline = $products | Where-Object { $_.id -eq "P-4-STD" } | Select-Object -First 1
Check "T12 下架 SKU（P-4-STD）不出现在 feed" ($null -eq $offline) "found=$($offline.id)"

$r = Send "GET" "/api/agent/feed?page=1&size=2" $auth $null
$p1 = To-JsonObj $r.Content
$r = Send "GET" "/api/agent/feed?page=2&size=2" $auth $null
$p2 = To-JsonObj $r.Content
$ids1 = @($p1.products | ForEach-Object { [string]$_.id })
$ids2 = @($p2.products | ForEach-Object { [string]$_.id })
$overlap = @($ids1 | Where-Object { $ids2 -contains $_ })
Check "T13 翻页稳定：第 1/2 页无重复 id" ($overlap.Count -eq 0) "overlap=$($overlap -join ',')"

$r = Send "GET" "/api/agent/feed?size=101" $auth $null
Check "T14 size=101 -> 400 且 param=`$.size" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.size') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed?size=100" $auth $null
Check "T15 size=100 -> 200" ($r.StatusCode -eq 200) "$($r.StatusCode)"

$r = Send "GET" "/api/agent/feed?page=0" $auth $null
Check "T16 page=0 -> 400 且 param=`$.page" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.page') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed?page=abc" $auth $null
Check "T17 page=abc -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/api/agent/feed?page=9999&size=50" $auth $null
$far = To-JsonObj $r.Content
Check "T18 超出范围页 -> 200 且 products=[]" ($r.StatusCode -eq 200 -and $far -and @($far.products).Count -eq 0 -and [int]$far.total -eq [int]$feed.total) "$($r.StatusCode) $($r.Content)"

# ============================================================
# 三、取真实在售 SKU 供购物车使用
# ============================================================
$skuA = $null; $priceA = $null; $skuB = $null; $priceB = $null
foreach ($p in $products) {
    if ($null -eq $skuA) { $skuA = [string]$p.id; $priceA = [int64]$p.price; continue }
    if ([string]$p.id -ne $skuA) { $skuB = [string]$p.id; $priceB = [int64]$p.price; break }
}
if ($null -eq $skuB) { $skuB = $skuA; $priceB = $priceA }
Write-Host "使用 SKU：$skuA（$priceA 分） / $skuB（$priceB 分）"

# ============================================================
# 四、cart 鉴权 / 幂等键
# ============================================================
$r = Send "GET" "/carts/cart_x" (Agent-Headers $null $Version) $null
Check "T19 cart 无 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/cart_x" $authOnly $null
Check "T20 cart 缺版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '@header.API-Version') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" $auth (To-JsonText @{})
Check "T21 POST 缺 Idempotency-Key -> 400" ($r.StatusCode -eq 400 -and $r.Content -match '@header.Idempotency-Key') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = "6ba7b810-9dad-11d1-80b4-00c04fd430c8" }) (To-JsonText @{})
Check "T22 Idempotency-Key 非 UUID v4 -> 400" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

# ============================================================
# 五、创建 / 查询 / 加购改量
# ============================================================
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{})
$empty = To-JsonObj $r.Content
$emptyOk = $r.StatusCode -eq 201 -and $empty -and $empty.id -match '^cart_' -and
           $empty.currency -eq "CNY" -and @($empty.line_items).Count -eq 0 -and
           [int64](@($empty.totals)[1].amount) -eq 0 -and $empty.expires_at -match 'Z$'
Check "T23 创建空车 -> 201，CNY、合计 0、expires_at UTC" $emptyOk "$($r.StatusCode) $($r.Content)"

$cartKey = New-Key
$cartBody = To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 2 }); buyer = @{ email = "d-selftest@example.com" } }
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $cartKey }) $cartBody
$cart = To-JsonObj $r.Content
$cartId = $null; $line = $null
if ($cart -and @($cart.line_items).Count -eq 1) { $cartId = [string]$cart.id; $line = @($cart.line_items)[0] }
$unit = $null
if ($line) { $unit = [int64]$line.item.unit_amount }
Check "T24 创建含行购物车 -> 201，行结构完整" ($r.StatusCode -eq 201 -and $cartId -and $line -and $line.id -match '^li_' -and $line.item.id -eq $skuA -and $line.quantity -eq 2 -and $cart.buyer.email -eq "d-selftest@example.com") "$($r.StatusCode) $($r.Content)"
Check "T25 unit_amount 为整数分且与 feed 当前价一致" ($null -ne $unit -and $unit -eq $priceA) "cart=$unit feed=$priceA"

$lineSum = $null
if ($line) { $lineSum = [int64](@($line.totals)[0].amount) }
Check "T26 行小计=单价×数量，total=subtotal=行小计" ([int64]$lineSum -eq ($unit * 2) -and [int64](@($cart.totals)[0].amount) -eq $lineSum -and [int64](@($cart.totals)[1].amount) -eq $lineSum) "unit=$unit line=$lineSum"

$r = Send "GET" "/carts/$cartId" $auth $null
$got = To-JsonObj $r.Content
Check "T27 GET 购物车 -> 200 且 id 一致" ($r.StatusCode -eq 200 -and $got -and [string]$got.id -eq $cartId) "$($r.StatusCode) $($r.Content)"

$r = Send "PUT" "/carts/$cartId" $auth (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 5 }) })
$put = To-JsonObj $r.Content
$putLine = $null
if ($put -and @($put.line_items).Count -eq 1) { $putLine = @($put.line_items)[0] }
$putOk = $r.StatusCode -eq 200 -and $putLine -and $putLine.quantity -eq 5 -and
         [int64](@($putLine.totals)[0].amount) -eq ($priceA * 5) -and
         [int64](@($put.totals)[1].amount) -eq ($priceA * 5) -and
         [string]$put.buyer.email -eq "d-selftest@example.com"
Check "T28 加购改量 PUT quantity 2->5 -> 200，合计重算且 buyer 保留" $putOk "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/$cartId" $auth $null
$persisted = To-JsonObj $r.Content
Check "T29 改量后 GET -> quantity=5 已持久化" ($r.StatusCode -eq 200 -and @($persisted.line_items)[0].quantity -eq 5) "$($r.StatusCode) $($r.Content)"

$r = Send "PUT" "/carts/$cartId" $auth (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 1 }); buyer = @{ email = "" } })
$cleared = To-JsonObj $r.Content
$rGet = Send "GET" "/carts/$cartId" $auth $null
$clearedGet = To-JsonObj $rGet.Content
$clearOk = $r.StatusCode -eq 200 -and $cleared -and (-not (Has-Prop $cleared "buyer")) -and $clearedGet -and (-not (Has-Prop $clearedGet "buyer"))
Check "T30 PUT buyer.email='' -> 清空邮箱（响应与 GET 均无 buyer）" $clearOk "$($r.StatusCode) $($r.Content)"

# ============================================================
# 六、参数校验 / 不可售商品
# ============================================================
$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 0 }) })
Check "T31 quantity=0 -> 400 且 param=`$.line_items[0].quantity" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.line_items\[0\]\.quantity') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 1000 }) })
Check "T32 quantity=1000 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) ('{"line_items":[{"id":"' + $skuA + '","quantity":1.5}]}')
Check "T33 quantity=1.5（非整数）-> 400，不得静默截断" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = "P-000-NOT-EXIST"; quantity = 1 }) })
Check "T34 不存在 SKU -> 404 PRODUCT_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"PRODUCT_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 1 }, @{ id = $skuA; quantity = 2 }) })
Check "T35 重复 SKU -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = (New-Key) }) (To-JsonText @{ line_items = @(); buyer = @{ email = "bad-email" } })
Check "T36 buyer.email 非法 -> 400 且 param=`$.buyer.email" ($r.StatusCode -eq 400 -and $r.Content -match '\$\.buyer\.email') "$($r.StatusCode) $($r.Content)"

$r = Send "PUT" "/carts/cart_not_exist_123" $auth (To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 1 }) })
Check "T37 PUT 不存在购物车 -> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

# ============================================================
# 七、幂等：重放、同键异体、失败缓存
# ============================================================
$replayKey = New-Key
$replayBody = To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 1 }) }
$first  = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $replayKey }) $replayBody
$second = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $replayKey }) $replayBody
Check "T38 同键同体重放 -> 201 相同响应 + Idempotent-Replayed" ($second.StatusCode -eq 201 -and $second.Replayed -eq "true" -and $second.Content -eq $first.Content) "status=$($second.StatusCode) replayed=$($second.Replayed)"

$conflictBody = To-JsonText @{ line_items = @(@{ id = $skuA; quantity = 2 }) }
$third = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $replayKey }) $conflictBody
Check "T39 同键异体 -> 409 ORDER_ALREADY_EXISTS" ($third.StatusCode -eq 409 -and $third.Content -match '"ORDER_ALREADY_EXISTS"' -and $third.Content -match 'request_not_idempotent') "$($third.StatusCode) $($third.Content)"

$failKey = New-Key
$failBody = To-JsonText @{ line_items = @(@{ id = "P-000-NOT-EXIST"; quantity = 1 }) }
$fail1 = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $failKey }) $failBody
$fail2 = Send "POST" "/carts" ($auth + @{ "Idempotency-Key" = $failKey }) $failBody
Check "T40 失败响应也缓存：重放 404 + Idempotent-Replayed" ($fail1.StatusCode -eq 404 -and $fail2.StatusCode -eq 404 -and $fail2.Replayed -eq "true") "first=$($fail1.StatusCode) replay=$($fail2.StatusCode) replayed=$($fail2.Replayed)"

# ============================================================
# 八、取消与 404 边界
# ============================================================
$r = Send "POST" "/carts/$cartId/cancel" $auth $null
Check "T41 cancel 缺 Idempotency-Key -> 400" ($r.StatusCode -eq 400 -and $r.Content -match '@header.Idempotency-Key') "$($r.StatusCode) $($r.Content)"

$cancelKey = New-Key
$c1 = Send "POST" "/carts/$cartId/cancel" ($auth + @{ "Idempotency-Key" = $cancelKey }) $null
$c1Body = To-JsonObj $c1.Content
Check "T42 取消 -> 200 返回取消前最终状态" ($c1.StatusCode -eq 200 -and $c1Body -and [string]$c1Body.id -eq $cartId -and @($c1Body.line_items).Count -eq 1) "$($c1.StatusCode) $($c1.Content)"

$c2 = Send "POST" "/carts/$cartId/cancel" ($auth + @{ "Idempotency-Key" = $cancelKey }) $null
Check "T43 取消重放 -> 200 相同响应 + Idempotent-Replayed" ($c2.StatusCode -eq 200 -and $c2.Replayed -eq "true" -and $c2.Content -eq $c1.Content) "status=$($c2.StatusCode) replayed=$($c2.Replayed)"

$r = Send "GET" "/carts/$cartId" $auth $null
Check "T44 取消后 GET -> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "POST" "/carts/$cartId/cancel" ($auth + @{ "Idempotency-Key" = (New-Key) }) $null
Check "T45 已取消再取消（新键）-> 404 CART_NOT_FOUND" ($r.StatusCode -eq 404 -and $r.Content -match '"CART_NOT_FOUND"') "$($r.StatusCode) $($r.Content)"

$r = Send "GET" "/carts/cart_not_exist_123" $auth $null
$err = To-JsonObj $r.Content
$errOk = $r.StatusCode -eq 404 -and $err -and $err.type -eq "invalid_request" -and $err.code -eq "CART_NOT_FOUND" -and
         -not [string]::IsNullOrWhiteSpace([string]$err.message) -and $err.param -eq '$.id'
Check "T46 错误对象含 type/code/message/param 且取值合规" $errOk "$($r.StatusCode) $($r.Content)"

# ============================================================
# 九、发现文档
# ============================================================
$wk = Send "GET" "/.well-known/acp.json" $null $null
$wkBody = To-JsonObj $wk.Content
$services = @($wkBody.capabilities.services)
$wkOk = $wk.StatusCode -eq 200 -and $wkBody -and
        $wkBody.protocol.name -eq "acp" -and
        (@($wkBody.protocol.supported_versions) -contains $Version) -and
        ($services -contains "product_feed") -and ($services -contains "carts") -and
        ($services -notcontains "checkout") -and
        ($wkBody.endpoints.product_feed -match "/api/agent/feed") -and
        ($wkBody.endpoints.carts -match "/carts")
Check "T47 发现文档公开可读，能力/端点声明正确且未提前声明 checkout" $wkOk "$($wk.StatusCode) $($wk.Content)"

# ============================================================
# 十、continue_url 形状（占位链接，见 README 已知限制 R-01）
# ============================================================
$cu = ""
if ($cart) { $cu = [string]$cart.continue_url }
$cuOk = $cu -match '^https?://' -and $cu -match ([regex]::Escape("/cart/$cartId")) -and $cu -notmatch '//cart'
Check "T48 continue_url 为绝对地址且含 /cart/{id}（无重复斜杠）" $cuOk "continue_url=$cu cartId=$cartId"

Write-Host ""
Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
