# Requires PowerShell 7, packaged applications and isolated PostgreSQL and Redis instances.
$ErrorActionPreference = 'Stop'
if ($env:AUTH_TEST_DB_URL -notmatch '^jdbc:postgresql://127\.0\.0\.1:\d+/auth_db$') {
    throw 'Set AUTH_TEST_DB_URL to the isolated local auth_db test database.'
}
if ($env:REDIS_TEST_PORT -notmatch '^\d+$') {
    throw 'Set REDIS_TEST_PORT to the isolated local Redis test port.'
}
$run = "target/auth-flow-$([Guid]::NewGuid())"
$null = New-Item -ItemType Directory -Path $run
$processes = [Collections.Generic.List[Diagnostics.Process]]::new()

function Get-LoopbackPort {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { return $listener.LocalEndpoint.Port } finally { $listener.Stop() }
}

function Start-TestService([string]$service, [hashtable]$settings) {
    $port = Get-LoopbackPort
    $jar = Get-Item "$service/target/$service-*.jar"
    $info = [Diagnostics.ProcessStartInfo]::new('java')
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    foreach ($arg in @('-Xmx256m', '-jar', $jar.FullName, "--server.port=$port", '--server.address=127.0.0.1',
            '--spring.main.banner-mode=off', '--logging.level.root=WARN')) {
        $info.ArgumentList.Add($arg)
    }
    foreach ($key in $settings.Keys) { $info.Environment[$key] = $settings[$key] }
    $process = [Diagnostics.Process]::Start($info)
    $processes.Add($process)
    $url = "http://127.0.0.1:$port"
    $deadline = [DateTime]::UtcNow.AddSeconds(90)
    while ([DateTime]::UtcNow -lt $deadline) {
        if ($process.HasExited) { throw "$service exited with code $($process.ExitCode)" }
        try {
            $health = Invoke-RestMethod "$url/actuator/health" -TimeoutSec 3
            if ($health.status -eq 'UP') { return $url }
        } catch { }
        Start-Sleep -Milliseconds 500
    }
    throw "$service failed readiness check"
}

function Assert-Api([string]$method, [string]$path, [int]$status, $payload = $null, $token = $null) {
    $params = @{
        Method = $method
        Uri = "$gateway/api/v1/$path"
        Headers = @{ 'Correlation-ID' = 'auth-flow' }
        SkipHttpErrorCheck = $true
        TimeoutSec = 20
    }
    if ($payload) {
        $params.ContentType = 'application/json'
        $params.Body = $payload | ConvertTo-Json -Compress
    }
    if ($token) { $params.Headers.Authorization = "Bearer $token" }
    $response = Invoke-WebRequest @params
    if ($response.StatusCode -ne $status) {
        throw "$method $path expected $status, received $($response.StatusCode)"
    }
    if (($response.Headers['Correlation-ID'] -join ',') -ne 'auth-flow') {
        throw "Unexpected Correlation-ID on $path"
    }
    Write-Host "$method $path -> $status"
    if ($status -eq 200 -or $status -eq 201) { return ($response.Content | ConvertFrom-Json) }
}

try {
    java infrastructure/GenerateJwtKeys.java "$run/keys"
    if ($LASTEXITCODE -ne 0) { throw 'Test key generation failed' }
    $auth = Start-TestService 'auth-service' @{
        SPRING_DATASOURCE_URL = $env:AUTH_TEST_DB_URL
        AUTH_DB_PASSWORD = ($env:AUTH_TEST_DB_PASSWORD ?? 'test')
        AUTH_JWT_ACCESS_PRIVATE_KEY = "file:./$run/keys/access-private.pem"
        AUTH_JWT_REFRESH_PRIVATE_KEY = "file:./$run/keys/refresh-private.pem"
        AUTH_JWT_ISSUER = 'https://auth.example.test'
    }
    $gateway = Start-TestService 'api-gateway' @{
        REDIS_HOST = '127.0.0.1'
        REDIS_PORT = $env:REDIS_TEST_PORT
        REDIS_PASSWORD = ($env:REDIS_TEST_PASSWORD ?? '')
        GATEWAY_QUOTA_NAMESPACE = "orderflow:test:$([Guid]::NewGuid())"
        AUTH_SERVICE_URL = $auth
        AUTH_JWT_ISSUER = 'https://auth.example.test'
        AUTH_JWT_ACCESS_PUBLIC_KEY = "file:./$run/keys/access-public.pem"
    }
    $credentials = @{email = "$([Guid]::NewGuid())@example.test"; password = [Guid]::NewGuid().ToString()}
    $user = Assert-Api POST auth/register 201 $credentials
    Assert-Api POST auth/register 409 $credentials
    Assert-Api GET users/me 401
    $login = Assert-Api POST auth/login 200 $credentials
    $me = Assert-Api GET users/me 200 $null $login.accessToken
    if ($me.id -ne $user.id -or $me.email -ne $credentials.email -or ($me.roles -join ',') -ne 'ROLE_USER') {
        throw 'Incorrect authenticated profile'
    }
    Assert-Api GET users/me 401 $null $login.refreshToken
    $pair = Assert-Api POST auth/refresh 200 @{refreshToken = $login.refreshToken}
    if ($login.accessToken -eq $pair.accessToken -or $login.refreshToken -eq $pair.refreshToken) {
        throw 'Token rotation failed'
    }
    $null = Assert-Api GET users/me 200 $null $pair.accessToken
    $logout = @{refreshToken = $pair.refreshToken}
    Assert-Api POST auth/logout 204 $logout
    Assert-Api POST auth/logout 204 $logout
    Assert-Api POST auth/refresh 401 $logout
} finally {
    foreach ($process in $processes) {
        if (!$process.HasExited) {
            $process.Kill($true)
            $process.WaitForExit()
        }
        $process.Dispose()
    }
    foreach ($file in 'access-private.pem','refresh-private.pem','access-public.pem') {
        $path = "$run/keys/$file"
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path }
    }
    if (Test-Path -LiteralPath "$run/keys") { Remove-Item -LiteralPath "$run/keys" }
    Remove-Item -LiteralPath $run
}
