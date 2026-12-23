# Run on a local demo only. Creates one unpaid owner quote, then replays it.
# Uses the disposable guest A unless another local account is provided.
param([ValidatePattern('^[a-z0-9][a-z0-9_-]+$')][string]$Project = 'roomscanner-commerce-m2')

$ErrorActionPreference = 'Stop'
function Invoke-DemoContainer([string]$Service, [string]$Command) {
    docker exec "$Project-$Service-1" sh -ec ($Command.Replace("`r",''))
    if ($LASTEXITCODE) { throw "$Service data check failed." }
}

$binding = docker port "$Project-web-1" 8080/tcp
if ($LASTEXITCODE -or $binding -notmatch '^127\.0\.0\.1:\d+$') { throw 'Expected loopback-only demo web port.' }
$api = "http://$binding/api"
$base = "$api/demo"
$email = $env:DEMO_EMAIL
$password = $env:DEMO_PASSWORD
if (!$email -and !$password) {
    $email = 'guest-a@example.test'
    $settings = Get-Content -LiteralPath (Join-Path $PSScriptRoot '../infra/.env.dev')
    $password = @(($settings -cmatch '^DEMO_PASSWORD_A=') -creplace '^DEMO_PASSWORD_A=', '')
    if ($password.Count -ne 1) { throw 'Run commerce-env.ps1 and commerce-accounts.ps1 before this check.' }
    $password = $password[0]
}
if (!$email -or !$password) { throw 'Provide both DEMO_EMAIL and DEMO_PASSWORD or neither.' }
Invoke-DemoContainer 'commerce-service' 'test "$SPRING_PROFILES_ACTIVE" = local,commerce-demo && test "$COMMERCE_RELAY_ENABLED" = true'
foreach ($job in 'kafka-tls','kafka-init') {
    $state = docker inspect --format '{{.State.Status}} {{.State.ExitCode}}' "$Project-$job-1"
    if ($LASTEXITCODE -or $state -ne 'exited 0') { throw "$job did not complete successfully." }
}
Invoke-DemoContainer 'kafka' 'openssl s_client -brief -verify_hostname kafka -verify_return_error -connect kafka:9092 -CAfile /etc/kafka/tls/ca/ca.crt </dev/null 2>&1 | grep -Fq "Verification: OK"'
Write-Output 'PASS Kafka TLS and initialization'

Invoke-DemoContainer 'postgres' @'
export PGPASSWORD="$COMMERCE_PASSWORD"
psql -XAt -h postgres -U commerce -d commerce -v ON_ERROR_STOP=1 -c "SELECT current_user, current_database()" | grep -Fxq "commerce|commerce"
for database in identity identity_a identity_b; do
    psql -XAt -h postgres -U commerce -d commerce -v ON_ERROR_STOP=1 -c "SELECT has_database_privilege(current_user, '$database', 'CONNECT')" | grep -Fxq f
    if psql -XAt -h postgres -U commerce -d "$database" -c "SELECT 1" >/dev/null 2>&1; then exit 1; fi
done
'@
Write-Output 'PASS Commerce PostgreSQL login and Identity database isolation'

Invoke-DemoContainer 'redis-commerce' @'
redis-cli -h redis-commerce --raw ping | grep -q "^NOAUTH"
export REDISCLI_AUTH="$REDIS_PASSWORD"
redis-cli -h redis-commerce --raw ping | grep -qx PONG
redis-cli -h redis-commerce --raw config get maxmemory-policy | grep -qx allkeys-lru
'@
Write-Output 'PASS Redis authentication and cache eviction policy'

function Get-Status([hashtable]$Headers) {
    try { $null = Invoke-WebRequest -Uri "$api/memberships/me" -Headers $Headers -TimeoutSec 20; 200 }
    catch { [int]$_.Exception.Response.StatusCode }
}
# The gateway decides who is calling: no token, or a forged customer header alone, is refused.
if ((Get-Status @{}) -ne 401) { throw 'Commerce answered a request without a session.' }
if ((Get-Status @{'X-Customer-Id'=[guid]::NewGuid().ToString()}) -ne 401) { throw 'Commerce trusted a browser-supplied customer.' }
Write-Output 'PASS Commerce refuses requests without an Identity session'

$cookies = New-Object Microsoft.PowerShell.Commands.WebRequestSession
$http = @{WebSession=$cookies; ContentType='application/json'; TimeoutSec=20; MaximumRedirection=0}
$signIn = @{email=$email; password=$password} | ConvertTo-Json -Compress
$token = (Invoke-RestMethod @http -Method Post -Uri "$api/auth/sessions" -Body $signIn).accessToken
try {
    $today = [DateTime]::UtcNow.AddHours(7)
    $body = @{stay=@{
        providerId='10b585c2-146d-4be1-aefb-bffe77ba0749'
        roomId='8cc667ad-ddec-470a-98b5-a21a8eac2994'
        cityCode='VN-HAN'
        checkInDate=$today.AddDays(7).ToString('yyyy-MM-dd')
        checkOutDate=$today.AddDays(8).ToString('yyyy-MM-dd')
        roomQuantity=1; adults=2; children=0
    }} | ConvertTo-Json -Compress
    $headers = @{'Idempotency-Key'=[guid]::NewGuid().ToString(); Authorization="Bearer $token"}
    $quote = Invoke-RestMethod @http -Method Post -Uri "$base/partner" -Headers $headers -Body $body
    $id = [guid]$quote.orderId
    $retry = Invoke-RestMethod @http -Method Post -Uri "$base/partner" -Headers $headers -Body $body
    if ($id -eq [guid]::Empty -or $retry.orderId -ne $id.ToString() -or
        $quote.paymentStatus -ne 'UNPAID' -or $retry.paymentStatus -ne 'UNPAID') {
        throw 'The replay did not return the original unpaid order.'
    }
    $query = @"
SELECT count(*)
FROM commerce_outbox q
JOIN commerce_outbox r ON r.kind='PMS_REPLY' AND r.dedup_key=q.dedup_key
JOIN commerce_inbox qi ON qi.source='local' AND qi.event_id=q.id::text
JOIN commerce_inbox ri ON ri.source='local' AND ri.event_id=r.id::text
WHERE q.kind='PMS_QUOTE' AND q.aggregate_id=r.aggregate_id
  AND q.published_at IS NOT NULL AND r.published_at IS NOT NULL
  AND r.payload->>'orderId'='$id'
  AND NOT EXISTS (SELECT 1 FROM commerce_payment WHERE booking_id='$id')
"@
    # The consumer can acknowledge before the producer records its Kafka acknowledgement.
    $deadline = [DateTime]::UtcNow.AddSeconds(10)
    do {
        $count = docker exec "$Project-postgres-1" psql -XAt -U commerce -d commerce -v ON_ERROR_STOP=1 -c $query
        if ($LASTEXITCODE) { throw 'Could not verify the owner exchange.' }
        if ($count -ne '0') { break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($count -ne '1') { throw 'Expected one published and consumed quote/reply pair.' }
    Write-Output "PASS Kafka owner quote and idempotent replay for $id. No CP payment."
} finally {
    $null = Invoke-RestMethod @http -Method Delete -Uri "$api/auth/sessions/current" -Headers @{Authorization="Bearer $token"}
}
