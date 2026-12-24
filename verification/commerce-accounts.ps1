# Only for a disposable local demo. Registers with Identity directly and activates without email.
param([ValidatePattern('^[a-z0-9][a-z0-9_-]+$')][string]$Project = 'roomscanner-commerce-m2')
$ErrorActionPreference = 'Stop'
$db = "$Project-postgres-1"
$binding = docker port "$Project-web-1" 8080/tcp
if ($LASTEXITCODE -or $binding -notmatch '^127\.0\.0\.1:\d+$') { throw 'Expected loopback-only demo web port.' }
$job = docker inspect --format '{{.State.Status}} {{.State.ExitCode}}' "$Project-identity-db-1"
if ($LASTEXITCODE -or $job -ne 'exited 0') { throw 'Local Identity bootstrap has not succeeded.' }
$api = "http://$binding/api"
$settings = Get-Content -LiteralPath (Join-Path $PSScriptRoot '../infra/.env.dev')

function Wait-DemoServices {
    $deadline = [DateTime]::UtcNow.AddMinutes(5)
    while ([DateTime]::UtcNow -lt $deadline) {
        $health = docker inspect --format '{{.State.Health.Status}}' "$Project-commerce-service-1"
        if ($LASTEXITCODE) { throw 'Start the local Commerce service first.' }
        if ($health -eq 'healthy') {
            # Empty credentials exercise the public Identity route without locking an account.
            $status = curl.exe -s --max-time 5 -o NUL -w "%{http_code}" -H 'Content-Type: application/json' -d '{}' "$api/auth/sessions"
            if ($status -eq '400') { return }
        }
        Start-Sleep -Seconds 3
    }
    throw 'Timed out waiting for Commerce readiness and Identity through the gateway.'
}

function Initialize-DemoGuest([string]$Shard, [string]$Country, [string]$DialCode) {
    $email = "guest-$Shard@example.test"
    $entry = @($settings -cmatch "^DEMO_PASSWORD_$($Shard.ToUpperInvariant())=.+$")
    if ($entry.Count -ne 1) { throw 'Run commerce-env.ps1 to generate the local demo passwords.' }
    $password = $entry[0].Split('=', 2)[1]
    $database = "identity_$Shard"
    $status = docker exec $db psql -XAt -U identity -d $database -v ON_ERROR_STOP=1 -c "SELECT status FROM customer_account WHERE email='$email'"
    if ($LASTEXITCODE) { throw "Cannot read demo shard $Shard." }
    if (!$status) {
        $form = @{
            email=$email; countryOfResidence=$Country; birthday='1990-01-01'
            phone=@{dialCode=$DialCode; number='5550100'}
            password=$password; repeatPassword=$password
        } | ConvertTo-Json -Compress
        $registered = $form | docker exec -i $db wget -T 45 -qO- --header 'Content-Type: application/json' --post-file=/dev/stdin http://identity-service:8081/auth/registrations
        if ($LASTEXITCODE) { throw "Identity could not register demo guest $Shard." }
        $id = [guid]($registered | ConvertFrom-Json).customerId
        # No mail delivery in this stack. Consume only this new fixture's activation record.
        $activate = @"
BEGIN;
UPDATE customer_account SET status='ACTIVE', version=version+1
 WHERE customer_id='$id' AND email='$email' AND status='PENDING_ACTIVATION';
UPDATE one_time_token SET used_at=now() WHERE customer_id='$id' AND purpose='ACTIVATION';
DELETE FROM outbox WHERE customer_id='$id' AND sent_at IS NULL;
COMMIT;
"@
        $null = docker exec $db psql -XAt -U identity -d $database -v ON_ERROR_STOP=1 -c $activate
        if ($LASTEXITCODE) { throw "Fixture activation failed on shard $Shard." }
    }
    $http = @{TimeoutSec=45; MaximumRedirection=0; ContentType='application/json'}
    $body = @{email=$email; password=$password} | ConvertTo-Json -Compress
    $session = Invoke-RestMethod @http -Method Post -Uri "$api/auth/sessions" -Body $body
    $headers = @{Authorization="Bearer $($session.accessToken)"}
    try {
        if ($session.customer.email -ne $email) { throw "Unexpected account on shard $Shard." }
        # Eureka can advertise Identity before it sees the healthy Commerce replica.
        for ($attempt = 0; $attempt -lt 30; $attempt++) {
            $member = Invoke-WebRequest @http -Uri "$api/memberships/me" -Headers $headers -SkipHttpErrorCheck
            if ($member.StatusCode -ne 503) { break }
            Start-Sleep -Seconds 3
        }
        if ($member.StatusCode -ne 200) { throw "Membership returned HTTP $($member.StatusCode)." }
    } finally {
        $null = Invoke-RestMethod @http -Method Delete -Uri "$api/auth/sessions/current" -Headers $headers
    }
    $revoked = Invoke-WebRequest @http -Uri "$api/memberships/me" -Headers $headers -SkipHttpErrorCheck
    if ($revoked.StatusCode -ne 401) { throw 'Expected 401 after sign-out.' }
    Write-Output "PASS Identity shard $Shard, gateway, Commerce and revocation"
}

Wait-DemoServices
Initialize-DemoGuest 'a' 'JP' '+81'
Initialize-DemoGuest 'b' 'KR' '+82'
