# Starts VINIX (the Spring Boot jar) unless it is already running. Used by the 09:10 scheduled task; you can also double-click start-vinix.bat.
# Settings and secrets come from your Windows user environment variables (ANTHROPIC_API_KEY, UPSTOX_CLIENT_ID, ...). Nothing secret is stored in this folder.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$port = if ($env:SERVER_PORT) { [int]$env:SERVER_PORT } else { 8080 }
if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) { Write-Host "VINIX is already running on port $port."; exit 0 }
$jar = Get-ChildItem -Path (Join-Path $root 'target') -Filter '*.jar' -ErrorAction SilentlyContinue | Where-Object { $_.Name -notlike '*.original' -and $_.Name -notlike '*-sources*' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $jar) { Write-Host 'No jar found in target\. Build it once: in IntelliJ open the Maven panel and run "package", or run: mvn clean package'; exit 1 }
$logs = Join-Path $root 'logs'; New-Item -ItemType Directory -Force -Path $logs | Out-Null
$log = Join-Path $logs ('vinix-' + (Get-Date -Format 'yyyy-MM-dd') + '.log')
$java = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
"[$(Get-Date -Format s)] starting $($jar.Name)" | Out-File -Append -Encoding utf8 $log
& $java '-Djava.net.preferIPv4Stack=true' -jar $jar.FullName *>> $log
