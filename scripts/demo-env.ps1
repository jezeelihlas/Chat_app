# Dot-source this in EVERY demo terminal (note the leading dot and space):
#
#   . .\scripts\demo-env.ps1
#   . .\scripts\demo-env.ps1 -Maven 'C:\tools\apache-maven-3.9.9\bin\mvn.cmd'   # if Maven is somewhere else
#
# It sets $mvn for this terminal and asks once for the TLS store password
# (the one you typed in generate-dev-certificates.ps1). Nothing is saved to disk.
param([string]$Maven)

if ($Maven) { $mvn = $Maven }
elseif (Get-Command mvn -ErrorAction SilentlyContinue) { $mvn = (Get-Command mvn).Source }
elseif (Test-Path "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd") { $mvn = "$env:USERPROFILE\tools\apache-maven-3.10.1\bin\mvn.cmd" }
else {
    $found = Get-ChildItem "$env:USERPROFILE\.m2\wrapper\dists" -Recurse -Filter mvn.cmd -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { $mvn = $found.FullName }
}
if (-not $mvn) { throw 'Maven not found. Run: . .\scripts\demo-env.ps1 -Maven C:\path\to\mvn.cmd' }

if (-not $env:SYNQ_TLS_TRUSTPASS) {
    $secure = Read-Host 'TLS store password (from generate-dev-certificates.ps1)' -AsSecureString
    $plain = [System.Net.NetworkCredential]::new('', $secure).Password
    $env:SYNQ_TLS_STOREPASS = $plain   # server: unlocks server.p12
    $env:SYNQ_TLS_TRUSTPASS = $plain   # client: unlocks client-truststore.p12
}
Write-Host "SYNQ demo terminal ready. Maven: $mvn"
