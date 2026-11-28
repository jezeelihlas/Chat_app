# Run from PowerShell. Requires JDK 17+ with keytool available.
$ErrorActionPreference = 'Stop'
$keyStore = 'server.p12'
$trustStore = 'client-truststore.p12'
$securePassword = Read-Host 'Enter a password for the local development stores' -AsSecureString
$passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
try {
    $env:SYNQ_TLS_STOREPASS = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
    keytool -genkeypair -alias lanlink -keyalg RSA -keysize 2048 -validity 365 -storetype PKCS12 -keystore $keyStore -storepass:env SYNQ_TLS_STOREPASS -keypass:env SYNQ_TLS_STOREPASS -dname 'CN=localhost' -ext 'SAN=dns:localhost,ip:127.0.0.1'
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the TLS server key store.' }
    keytool -exportcert -alias lanlink -keystore $keyStore -storepass:env SYNQ_TLS_STOREPASS -rfc -file lanlink.crt
    if ($LASTEXITCODE -ne 0) { throw 'Could not export the development certificate.' }
    keytool -importcert -alias lanlink -file lanlink.crt -storetype PKCS12 -keystore $trustStore -storepass:env SYNQ_TLS_STOREPASS -noprompt
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the client trust store.' }
    Write-Host 'Created local development TLS key/trust stores.'
    Write-Host 'Keep these files private. Add the server LAN IP to the certificate SAN before using across laptops.'
}
finally {
    Remove-Item Env:SYNQ_TLS_STOREPASS -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
}
