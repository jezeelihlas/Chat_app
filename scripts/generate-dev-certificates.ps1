# Run from PowerShell in the project folder. Requires JDK 17+ with keytool on PATH.
#
#   .\scripts\generate-dev-certificates.ps1                          # localhost / 127.0.0.1 only
#   .\scripts\generate-dev-certificates.ps1 -LanIp 192.168.137.1     # add the server laptop's LAN IP (two-laptop demo)
#   .\scripts\generate-dev-certificates.ps1 -DetectLanIp             # add every active IPv4 address of this computer
#   add -Force to replace existing server.p12 / client-truststore.p12
#
# Copy client-truststore.p12 (public certificate only) to every client laptop. Never copy server.p12.
param(
    [string[]]$LanIp = @(),
    [switch]$DetectLanIp,
    [switch]$Force
)
$ErrorActionPreference = 'Stop'
$keyStore = 'server.p12'
$trustStore = 'client-truststore.p12'

if ((Test-Path $keyStore) -or (Test-Path $trustStore)) {
    if (-not $Force) { throw "server.p12 or client-truststore.p12 already exists. Re-run with -Force to replace them." }
    Remove-Item $keyStore, $trustStore, 'lanlink.crt' -ErrorAction SilentlyContinue
}

$addresses = New-Object System.Collections.Generic.List[string]
foreach ($ip in $LanIp) { if ($ip) { $addresses.Add($ip.Trim()) } }
if ($DetectLanIp) {
    Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -ne '127.0.0.1' -and $_.IPAddress -notlike '169.254.*' } |
        ForEach-Object { $addresses.Add($_.IPAddress) }
}
foreach ($ip in $addresses) {
    $parsed = $null
    if (-not [System.Net.IPAddress]::TryParse($ip, [ref]$parsed)) { throw "Not an IP address: $ip" }
}
# The certificate is valid for every name/IP listed here; clients verify the address they typed against it.
$san = (@('dns:localhost', 'ip:127.0.0.1') + ($addresses | Select-Object -Unique | ForEach-Object { "ip:$_" })) -join ','
Write-Host "Certificate SAN: $san"

$securePassword = Read-Host 'Enter a password for the local development stores' -AsSecureString
$passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
try {
    $env:SYNQ_TLS_STOREPASS = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
    keytool -genkeypair -alias lanlink -keyalg RSA -keysize 2048 -validity 365 -storetype PKCS12 -keystore $keyStore -storepass:env SYNQ_TLS_STOREPASS -keypass:env SYNQ_TLS_STOREPASS -dname 'CN=localhost' -ext "SAN=$san"
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the TLS server key store.' }
    keytool -exportcert -alias lanlink -keystore $keyStore -storepass:env SYNQ_TLS_STOREPASS -rfc -file lanlink.crt
    if ($LASTEXITCODE -ne 0) { throw 'Could not export the development certificate.' }
    keytool -importcert -alias lanlink -file lanlink.crt -storetype PKCS12 -keystore $trustStore -storepass:env SYNQ_TLS_STOREPASS -noprompt
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the client trust store.' }
    Write-Host 'Created server.p12 (keep private) and client-truststore.p12 (copy to client laptops).'
    if ($addresses.Count -eq 0) { Write-Host 'Only localhost is in the SAN. For two laptops re-run with -LanIp <server IP> -Force.' }
}
finally {
    Remove-Item Env:SYNQ_TLS_STOREPASS -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
}
