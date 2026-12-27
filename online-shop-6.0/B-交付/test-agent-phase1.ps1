# B 部分自测脚本 · 阶段一（feed 接口 + 发现文档）
# 用法：powershell -ExecutionPolicy Bypass -File test-agent-phase1.ps1 [-BaseUrl http://localhost:8080] [-ApiKey grp13-test-key-2026-11-19]
# 兼容 Windows PowerShell 5.1 / PowerShell 7+（用 HttpClient，不依赖 -SkipHttpErrorCheck）
# 覆盖：鉴权（无/错/对）、版本头（缺/错/对）、分页（正常/超限/空页）、
#       字段规范（整数分、必要字段、images 数组、attributes 对象）、
#       排序稳定性、翻页去重、发现文档 acp.json
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$ApiKey  = "grp13-local-dev-key"
)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
$script:pass = 0; $script:fail = 0
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(20)

function Check($name, $condition, $detail = "") {
    if ($condition) { $script:pass++; Write-Host ("[PASS] " + $name) -ForegroundColor Green }
    else { $script:fail++; Write-Host ("[FAIL] " + $name + "  " + $detail) -ForegroundColor Red }
}

function HttpGet($url, $headers) {
    $req = New-Object System.Net.Http.HttpRequestMessage([System.Net.Http.HttpMethod]::Get, $url)
    if ($headers) {
        foreach ($k in $headers.Keys) { [void]$req.Headers.TryAddWithoutValidation($k, $headers[$k]) }
    }
    try {
        $resp = $client.SendAsync($req).Result
        $body = $resp.Content.ReadAsStringAsync().Result
        return [pscustomobject]@{ StatusCode = [int]$resp.StatusCode; Content = $body }
    } catch {
        return [pscustomobject]@{ StatusCode = -1; Content = $_.Exception.Message }
    }
}

function Agent-Headers($key, $version) {
    $h = @{}
    if ($null -ne $key)     { $h["Authorization"] = "Bearer $key" }
    if ($null -ne $version) { $h["API-Version"]   = $version }
    return $h
}

function To-Json($text) { try { return $text | ConvertFrom-Json } catch { return $null } }

Write-Host "===== 阶段一自测：$BaseUrl ====="

# --- 鉴权 ---
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $null "2026-11-19")
Check "T01 无 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers "wrong-key" "2026-11-19")
Check "T02 错误 token -> 401 UNAUTHORIZED" ($r.StatusCode -eq 401 -and $r.Content -match '"UNAUTHORIZED"') "$($r.StatusCode) $($r.Content)"

# --- 版本头 ---
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $ApiKey $null)
Check "T03 缺版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$h = Agent-Headers $ApiKey "2020-01-01"
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" $h
Check "T04 错误版本头 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

# --- 正常调用与结构 ---
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $ApiKey "2026-11-19")
Check "T05 正常调用 -> 200" ($r.StatusCode -eq 200) $r.StatusCode
$body = To-Json $r.Content
Check "T06 响应外层为 {page,size,total,products}" ($body -and $null -ne $body.page -and $null -ne $body.size -and $null -ne $body.total -and $null -ne $body.products)
Check "T07 products 是数组" ($body -and $body.products -is [array]) ($body.products.GetType().Name)
if ($body -and $body.products.Count -gt 0) {
    $p = $body.products[0]
    Check "T08 每条含 id/name/price/stock 必填字段" ($p.id -and $p.name -and ($null -ne $p.price) -and ($null -ne $p.stock)) ($p | ConvertTo-Json -Compress -Depth 3)
    Check "T09 price 为非负整数（分）" (($p.price -eq [math]::Truncate($p.price)) -and ($p.price -ge 0)) $p.price
    Check "T10 stock 为非负整数" (($p.stock -eq [math]::Truncate($p.stock)) -and ($p.stock -ge 0)) $p.stock
    Check "T11 images 是数组" ($null -eq $p.images -or $p.images -is [array]) ($p.images | Out-String)
    Check "T12 attributes 是对象" ($null -eq $p.attributes -or $p.attributes -is [System.Management.Automation.PSCustomObject]) ($p.attributes | Out-String)
    Check "T13 created_at 为 ISO 8601 UTC（Z 结尾）" ($null -eq $p.created_at -or $p.created_at -match '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$') $p.created_at
    Check "T14 description 无 HTML 标签" ($null -eq $p.description -or $p.description -notmatch '<[a-zA-Z/][^>]*>') $p.description
}

# --- 分页 ---
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=101" (Agent-Headers $ApiKey "2026-11-19")
Check "T15 size=101 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400 -and $r.Content -match '"INVALID_PARAMS"') "$($r.StatusCode) $($r.Content)"

$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=100" (Agent-Headers $ApiKey "2026-11-19")
Check "T16 size=100 -> 200" ($r.StatusCode -eq 200) $r.StatusCode

$r = HttpGet "$BaseUrl/api/agent/feed?page=0&size=10" (Agent-Headers $ApiKey "2026-11-19")
Check "T17 page=0 -> 400 INVALID_PARAMS" ($r.StatusCode -eq 400) "$($r.StatusCode) $($r.Content)"

$r = HttpGet "$BaseUrl/api/agent/feed?page=999&size=10" (Agent-Headers $ApiKey "2026-11-19")
$empty = To-Json $r.Content
Check "T17b 超出范围页 -> 200 且 products 为空" ($r.StatusCode -eq 200 -and $empty -and $empty.products.Count -eq 0) "$($r.StatusCode) $($r.Content)"

# --- 排序稳定性 / 翻页去重 ---
$a = To-Json (HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $ApiKey "2026-11-19")).Content
$b = To-Json (HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $ApiKey "2026-11-19")).Content
Check "T18 两次请求首页顺序一致（排序稳定）" ($a -and $a.products.Count -gt 0 -and $a.products[0].id -eq $b.products[0].id) "$($a.products[0].id) vs $($b.products[0].id)"

$p1 = To-Json (HttpGet "$BaseUrl/api/agent/feed?page=1&size=3" (Agent-Headers $ApiKey "2026-11-19")).Content
$p2 = To-Json (HttpGet "$BaseUrl/api/agent/feed?page=2&size=3" (Agent-Headers $ApiKey "2026-11-19")).Content
if ($p1.total -gt 3) {
    $ids = @($p1.products | ForEach-Object { $_.id }) + @($p2.products | ForEach-Object { $_.id })
    Check "T19 翻页第 1/2 页无重复 id" (($ids | Select-Object -Unique).Count -eq $ids.Count) ($ids -join ",")
} else {
    Write-Host "[SKIP] T19 数据不足两页，跳过翻页去重检查" -ForegroundColor Yellow
}

# --- 发现文档 ---
$wk = HttpGet "$BaseUrl/.well-known/acp.json" $null
Check "T20 /.well-known/acp.json -> 200（无鉴权）" ($wk.StatusCode -eq 200) $wk.StatusCode
$wkBody = To-Json $wk.Content
Check "T21 capabilities.services 含 product_feed/carts/checkout 且 endpoints 含 checkout_sessions" ($wkBody -and ($wkBody.capabilities.services -contains "product_feed") -and ($wkBody.capabilities.services -contains "carts") -and ($wkBody.capabilities.services -contains "checkout") -and $wkBody.endpoints.checkout_sessions) $wk.Content
Check "T22 endpoints.product_feed 指向 /api/agent/feed" ($wkBody -and $wkBody.endpoints.product_feed -match "/api/agent/feed") $wk.Content

# --- 错误对象结构 ---
$r = HttpGet "$BaseUrl/api/agent/feed?page=1&size=10" (Agent-Headers $null "2026-11-19")
$err = To-Json $r.Content
Check "T23 错误对象含 type/code/message/param 四字段" ($err -and $err.type -and $err.code -and $err.message -and $null -ne $err.param) $r.Content
Check "T24 错误 type 为协议三值之一" ($err -and @("invalid_request","request_not_idempotent","processing_error") -contains $err.type) $err.type

Write-Host ""
Write-Host "===== 结果：PASS $script:pass / FAIL $script:fail ====="
if ($script:fail -gt 0) { exit 1 }
