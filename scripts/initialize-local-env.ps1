[CmdletBinding()]
param([string]$OpenSslPath, [switch]$RotateGrpcCertificates, [switch]$UpdateServicePorts)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$secrets = Join-Path $root 'secrets'
$services = @(Get-ChildItem -LiteralPath (Join-Path $root 'services') -Directory |
    Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName '.env.example') -PathType Leaf } |
    Sort-Object Name)
$certificates = @{
    'accounts-server' = 'DNS:localhost,IP:127.0.0.1'
    'coins-server' = 'DNS:localhost,IP:127.0.0.1'
    'challenge-server' = 'DNS:localhost,IP:127.0.0.1'
    'video-proof-server' = 'DNS:localhost,IP:127.0.0.1'
    'moderation-server' = 'DNS:localhost,IP:127.0.0.1'
    'moderation-client' = 'URI:spiffe://fitness.local/moderation-service'
    'identity-server' = 'DNS:localhost,IP:127.0.0.1'
    'identity-client' = 'URI:spiffe://fitness.local/identity-service'
    'gateway-client' = 'URI:spiffe://fitness.local/gateway-service'
    'challenge-client' = 'URI:spiffe://fitness.local/challenge-service'
    'video-proof-client' = 'URI:spiffe://fitness.local/video-proof-service'
}
$tlsFiles = @('ca.crt', 'ca.key')
foreach ($name in $certificates.Keys) {
    $tlsFiles += "$name.crt", "$name-pkcs8.key"
}
$jwtFiles = 'identity-jwt-private.pem', 'identity-jwt-public.pem'

function Test-MaterialSet([string[]]$Names) {
    $present = @($Names | Where-Object { Test-Path -LiteralPath (Join-Path $secrets $_) -PathType Leaf })
    if ($present.Count -eq 0) { return $false }
    if ($present.Count -ne $Names.Count) {
        throw "Incomplete key or certificate set in $secrets. Restore the missing files before retrying."
    }
    return $true
}

function Invoke-OpenSsl {
    & $OpenSslPath @args
    if ($LASTEXITCODE -ne 0) { throw "OpenSSL failed (exit code $LASTEXITCODE)." }
}

if ($services.Count -eq 0) {
    throw 'No service .env.example files found.'
}

$existingCa = Test-Path -LiteralPath (Join-Path $secrets 'ca.crt') -PathType Leaf
$existingCaKey = Test-Path -LiteralPath (Join-Path $secrets 'ca.key') -PathType Leaf
$missingCertificates = @()
foreach ($name in $certificates.Keys) {
    $certificatePresent = Test-Path -LiteralPath (Join-Path $secrets "$name.crt") -PathType Leaf
    $keyPresent = Test-Path -LiteralPath (Join-Path $secrets "$name-pkcs8.key") -PathType Leaf
    if ($certificatePresent -ne $keyPresent) {
        throw "Incomplete certificate pair for $name in $secrets."
    }
    if (-not $certificatePresent) { $missingCertificates += $name }
}
if ($existingCaKey -and -not $existingCa -and -not $RotateGrpcCertificates) {
    throw 'The gRPC CA certificate is missing. Restore it or use -RotateGrpcCertificates.'
}
if (-not $existingCa -and $missingCertificates.Count -ne $certificates.Count -and -not $RotateGrpcCertificates) {
    throw 'The gRPC CA certificate is missing. Restore it or use -RotateGrpcCertificates.'
}
if ($existingCa -and -not $existingCaKey -and $missingCertificates.Count -gt 0 -and -not $RotateGrpcCertificates) {
    throw 'The gRPC CA private key is missing. Use -RotateGrpcCertificates to replace the local gRPC certificate set.'
}
$hasTls = $existingCa -and $missingCertificates.Count -eq 0 -and -not $RotateGrpcCertificates
$hasJwt = Test-MaterialSet $jwtFiles
if (-not $hasTls -or -not $hasJwt) {
    if (-not $OpenSslPath) {
        $postgresOpenSsl = Join-Path $env:ProgramFiles 'PostgreSQL/17/bin/openssl.exe'
        if (Test-Path -LiteralPath $postgresOpenSsl -PathType Leaf) {
            $OpenSslPath = $postgresOpenSsl
        } else {
            $OpenSslPath = (Get-Command openssl -CommandType Application -ErrorAction SilentlyContinue |
                Select-Object -First 1).Source
        }
    }
    if (-not $OpenSslPath) {
        throw 'OpenSSL is required. Pass -OpenSslPath with the full path to openssl.exe.'
    }

    New-Item -ItemType Directory -Path $secrets -Force | Out-Null
    $stage = Join-Path $secrets ([guid]::NewGuid().ToString())
    New-Item -ItemType Directory -Path $stage | Out-Null
    Push-Location -LiteralPath $stage
    try {
        $publish = @()
        if (-not $hasTls) {
            '[req]' | Set-Content -LiteralPath request.cnf -Encoding ascii
            if ($existingCa -and $existingCaKey -and -not $RotateGrpcCertificates) {
                Copy-Item -LiteralPath (Join-Path $secrets 'ca.crt') -Destination ca.crt
                Copy-Item -LiteralPath (Join-Path $secrets 'ca.key') -Destination ca.key
                $namesToCreate = $missingCertificates
            } else {
                Invoke-OpenSsl req -config request.cnf -new -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -sha256 -days 365 `
                -subj '/CN=Fitness Local gRPC CA' -addext 'basicConstraints=critical,CA:TRUE,pathlen:0' `
                -addext 'keyUsage=critical,keyCertSign,cRLSign' -keyout ca.key -out ca.crt
                $namesToCreate = @($certificates.Keys)
                $publish += 'ca.crt', 'ca.key'
            }
            foreach ($name in ($namesToCreate | Sort-Object)) {
                $usage = 'serverAuth'
                $purpose = 'sslserver'
                if ($name.EndsWith('-client')) {
                    $usage = 'clientAuth'
                    $purpose = 'sslclient'
                }
                @(
                    'basicConstraints=critical,CA:FALSE'
                    'keyUsage=critical,digitalSignature'
                    "extendedKeyUsage=$usage"
                    "subjectAltName=$($certificates[$name])"
                ) | Set-Content -LiteralPath "$name.ext" -Encoding ascii
                Invoke-OpenSsl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$name-pkcs8.key"
                Invoke-OpenSsl req -config request.cnf -new -key "$name-pkcs8.key" -subj "/CN=$name" -out "$name.csr"
                Invoke-OpenSsl x509 -req -in "$name.csr" -CA ca.crt -CAkey ca.key -CAcreateserial `
                    -days 30 -sha256 -extfile "$name.ext" -out "$name.crt"
                Invoke-OpenSsl verify -CAfile ca.crt -purpose $purpose "$name.crt"
                $publish += "$name.crt", "$name-pkcs8.key"
            }
        }
        if (-not $hasJwt) {
            Invoke-OpenSsl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out $jwtFiles[0]
            Invoke-OpenSsl pkey -in $jwtFiles[0] -pubout -out $jwtFiles[1]
            $publish += $jwtFiles
        }

        $published = @()
        $backedUp = @()
        $backup = $null
        try {
            if ($RotateGrpcCertificates) {
                $backup = Join-Path $secrets ("grpc-backup-" + [guid]::NewGuid().ToString())
                New-Item -ItemType Directory -Path $backup | Out-Null
                foreach ($name in $tlsFiles) {
                    $source = Join-Path $secrets $name
                    if (Test-Path -LiteralPath $source -PathType Leaf) {
                        Move-Item -LiteralPath $source -Destination (Join-Path $backup $name)
                        $backedUp += $name
                    }
                }
            }
            foreach ($name in $publish) {
                $destination = Join-Path $secrets $name
                [IO.File]::Move((Join-Path $stage $name), $destination)
                $published += $destination
            }
        } catch {
            foreach ($path in $published) { Remove-Item -LiteralPath $path }
            foreach ($name in $backedUp) {
                Move-Item -LiteralPath (Join-Path $backup $name) -Destination (Join-Path $secrets $name)
            }
            throw
        }
        if ($backup) { Write-Output "Previous gRPC files saved in $backup. Restart services using gRPC certificates." }
    } finally {
        Pop-Location
        Get-ChildItem -LiteralPath $stage -File -Force | Remove-Item
        Remove-Item -LiteralPath $stage
    }
}

# By default, append only missing template keys. Preserve comments and local secrets.
function Update-LocalEnv([string]$Directory) {
    $template = Join-Path $Directory '.env.example'
    $envFile = Join-Path $Directory '.env'
    if (-not (Test-Path -LiteralPath $envFile)) {
        [IO.File]::Copy($template, $envFile)
        return
    }

    $existing = [IO.File]::ReadAllText($envFile)
    # Explicit migration of former defaults. Preserve custom settings and line endings.
    if ($UpdateServicePorts) {
        $updated = $existing
        switch (Split-Path $Directory -Leaf) {
            'identity-service' {
                $updated = $updated -replace '(?m)^([ \t]*IDENTITY_SESSION_GRPC_PORT[ \t]*[:=][ \t]*)9093(?=[ \t]*\r?$)', '${1}9090'
                $updated = $updated -replace '(?m)^[ \t]*IDENTITY_MANAGEMENT_PORT[ \t]*[:=][ \t]*9080[ \t]*(\r?\n|$)', ''
            }
            'gateway-service' {
                $updated = $updated -replace '(?m)^([ \t]*IDENTITY_SESSION_PORT[ \t]*[:=][ \t]*)9093(?=[ \t]*\r?$)', '${1}9090'
                $updated = $updated -replace '(?m)^[ \t]*MANAGEMENT_PORT[ \t]*[:=][ \t]*9088[ \t]*(\r?\n|$)', ''
            }
            'video-proof-service' {
                $updated = $updated -replace '(?m)^([ \t]*VIDEO_PROOF_CHALLENGE_GRPC_PORT[ \t]*[:=][ \t]*)9094(?=[ \t]*\r?$)', '${1}9093'
            }
        }
        if ($updated -cne $existing) {
            [IO.File]::WriteAllText($envFile, $updated)
            $existing = $updated
        }
    }

    $keys = @{}
    foreach ($line in ($existing -split '\r?\n')) {
        if ($line -match '^\s*([A-Z0-9_]+)\s*[:=]') { $keys[$Matches[1]] = $true }
    }

    $pending = @()
    $additions = @()
    foreach ($line in [IO.File]::ReadAllLines($template)) {
        if ($line -notmatch '^([A-Z0-9_]+)=') {
            $pending += $line
            continue
        }
        $key = $Matches[1]
        if (-not $keys.ContainsKey($key)) {
            $additions += $pending + $line
            $keys[$key] = $true
        }
        $pending = @()
    }

    if ($additions.Count -gt 0) {
        $newline = if ($existing.Contains("`r`n")) { "`r`n" } else { "`n" }
        $prefix = if ($existing.Length -gt 0 -and -not $existing.EndsWith("`n")) { $newline } else { '' }
        [IO.File]::AppendAllText($envFile, $prefix + ($additions -join $newline) + $newline)
    }
}

foreach ($service in $services) {
    Update-LocalEnv $service.FullName
    Write-Output "Ready: services/$($service.Name)/.env"
}

Write-Output 'Check local database credentials in the service .env files before starting the services.'
