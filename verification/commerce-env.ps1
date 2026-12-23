# PowerShell 7. Append missing settings only, preserving keys used by existing volumes.
$ErrorActionPreference = 'Stop'
$file = Join-Path $PSScriptRoot '../infra/.env.dev'
$existing = if (Test-Path -LiteralPath $file) { Get-Content -LiteralPath $file }
$keys = 'REGISTRY_PASSWORD','DATA_ADMIN_PASSWORD','IDENTITY_PASSWORD','DISCOVERY_PASSWORD',
    'COMMERCE_PASSWORD','EVENT_PASSWORD','NOTIFICATION_PASSWORD','REVIEW_PASSWORD',
    'COMMERCE_WEBHOOK_SECRET','GATEWAY_REDIS_PASSWORD','GATEWAY_COMMERCE_SECRET','ROOMSCANNER_IDENTITY_ACCESS_KEY',
    'ROOMSCANNER_IDENTITY_SEALING_KEY','DEMO_PASSWORD_A','DEMO_PASSWORD_B','ROOMSCANNER_IMAGE_TAG'
$lines = foreach ($key in $keys) {
    if ($existing -match "^\s*$key\s*=") { continue }
    $bytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $value = switch -Wildcard ($key) {
        'ROOMSCANNER_IMAGE_TAG' { 'commerce-demo' }
        'ROOMSCANNER_IDENTITY_*' { [Convert]::ToBase64String($bytes) }
        'DEMO_PASSWORD_*' { 'G7!' + [Convert]::ToBase64String($bytes) }
        default { [Convert]::ToHexString($bytes) }
    }
    "$key=$value"
}
if ($lines) {
    if ($existing) { Add-Content -LiteralPath $file -Value '' }
    Add-Content -LiteralPath $file -Value $lines
}
Write-Output 'Demo settings ready in ignored infra/.env.dev. Keep it private.'
