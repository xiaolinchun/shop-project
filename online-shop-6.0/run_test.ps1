# 商家智能体接口 POST /api/agent/chat 重复测试脚本
# 用法示例：
#   .\run_test.ps1                                        # 默认问题，自动生成 session 与幂等键
#   .\run_test.ps1 -Question "有现货吗？" -ProductId P-1-STD
#   .\run_test.ps1 -Replay                                # 原样重放上一次请求，验证幂等缓存
#   .\run_test.ps1 -SessionId s-123 -Question "那续航呢？"  # 指定会话，验证多轮衔接
#   .\run_test.ps1 -BaseUrl http://127.0.0.1:18080        # 换端口
param(
    [string]$Question = "AirPods Pro 2 支持主动降噪吗？库存还有多少？",
    [string]$ProductId = "P-6-STD",
    [string]$SessionId = "",
    [string]$IdempotencyKey = "",
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$ApiKey = "grp13-local-dev-key",
    [string]$ApiVersion = "2026-11-19",
    [switch]$Replay
)

$ErrorActionPreference = "Stop"
$stateFile = Join-Path $env:TEMP "agent-chat-last-state.json"
$bodyFile = Join-Path $env:TEMP "agent-chat-body-$PID.json"

# -Replay：复用上次的 session_id / question / product_id / 幂等键，
# 三者必须与原请求完全一致，否则请求指纹不同会被后端判 409
if ($Replay) {
    if (-not (Test-Path $stateFile)) { throw "没有上次的调用记录，请先不带 -Replay 跑一次" }
    $last = Get-Content $stateFile -Raw -Encoding UTF8 | ConvertFrom-Json
    if (-not $PSBoundParameters.ContainsKey("Question"))   { $Question = $last.question }
    if (-not $PSBoundParameters.ContainsKey("ProductId"))  { $ProductId = $last.context.product_id }
    if (-not $SessionId)                                    { $SessionId = $last.session_id }
    if (-not $IdempotencyKey)                               { $IdempotencyKey = $last.idempotency_key }
}

# 幂等键：未传入则新生成 UUID v4（校验要求第三段以 4 开头、第四段以 8/9/a/b 开头）
if (-not $IdempotencyKey) { $IdempotencyKey = [guid]::NewGuid().ToString() }

# 会话 id：未指定则按时间戳新建
if (-not $SessionId) { $SessionId = "s-" + (Get-Date -Format "yyyyMMddHHmmss") }

# 请求体（中文用 UTF-8 无 BOM 落盘，避免 PowerShell 控制台编码影响）
$payload = @{ session_id = $SessionId; question = $Question; context = @{ product_id = $ProductId } }
$json = $payload | ConvertTo-Json -Depth 5 -Compress
[System.IO.File]::WriteAllText($bodyFile, $json, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "URL      : $BaseUrl/api/agent/chat"
Write-Host "session  : $SessionId"
Write-Host "idem-key : $IdempotencyKey"
Write-Host "question : $Question"
Write-Host "product  : $ProductId"
Write-Host ("-" * 60)

$resp = $null
try {
    $resp = Invoke-WebRequest -Uri "$BaseUrl/api/agent/chat" -Method Post -UseBasicParsing `
        -Headers @{
            Authorization     = "Bearer $ApiKey"
            "API-Version"     = $ApiVersion
            "Idempotency-Key" = $IdempotencyKey
        } `
        -ContentType "application/json; charset=utf-8" `
        -Body ([System.IO.File]::ReadAllBytes($bodyFile)) `
        -TimeoutSec 60
    $status = $resp.StatusCode
    $text = [System.Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
} catch {
    $status = $_.Exception.Response.StatusCode.value__
    # PowerShell 5.1 优先从 ErrorDetails 取响应体，取不到再回落到流
    $text = $_.ErrorDetails.Message
    if (-not $text) {
        try {
            $stream = $_.Exception.Response.GetResponseStream()
            $stream.Position = 0
            $text = (New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)).ReadToEnd()
        } catch {
            $text = $_.Exception.Message
        }
    }
}

$replayed = $null
if ($resp -and $resp.Headers.ContainsKey("Idempotent-Replayed")) {
    $replayed = $resp.Headers["Idempotent-Replayed"]
}

Write-Host "HTTP $status" -ForegroundColor Cyan
if ($replayed) { Write-Host "Idempotent-Replayed: $replayed" -ForegroundColor Yellow }
Write-Host "response : $text"

# 记录本次调用参数，供 -Replay 原样重放
$payload | Add-Member -NotePropertyName idempotency_key -NotePropertyValue $IdempotencyKey
$payload | ConvertTo-Json -Depth 5 -Compress |
    ForEach-Object { [System.IO.File]::WriteAllText($stateFile, $_, (New-Object System.Text.UTF8Encoding($false))) }

if ($status -eq 200) {
    $obj = $text | ConvertFrom-Json
    Write-Host ("-" * 60)
    Write-Host "answer   : $($obj.answer)"
    Write-Host "products : $($obj.products -join ', ')"
} else {
    Write-Host "调用失败，检查 API Key / API-Version / Idempotency-Key 或后端日志" -ForegroundColor Red
}
