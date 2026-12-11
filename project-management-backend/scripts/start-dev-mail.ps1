param([int]$SmtpPort = 1025, [int]$ApiPort = 8025)

$ErrorActionPreference = 'Stop'
$mailCache = Join-Path (Split-Path -Parent $PSScriptRoot) '.cache/greenmail'
$mailVersion = '2.1.17'
$mailJar = Join-Path $mailCache "greenmail-standalone-$mailVersion.jar"
New-Item -ItemType Directory -Force -Path $mailCache | Out-Null
$mailPidPath = Join-Path $mailCache 'server.pid'
if (Test-Path -LiteralPath $mailPidPath) {
    $previousMailProcess = Get-Process -Id ([int](Get-Content -LiteralPath $mailPidPath)) -ErrorAction SilentlyContinue
    if ($previousMailProcess) {
        try {
            $mailReadiness = Invoke-WebRequest -UseBasicParsing -Uri "http://127.0.0.1:$ApiPort/api/service/readiness" -TimeoutSec 2
            if ($mailReadiness.StatusCode -eq 200) {
                Write-Output "Local SMTP capture service is already running on 127.0.0.1:$SmtpPort"
                exit 0
            }
        } catch { }
    }
}
if (-not (Test-Path -LiteralPath $mailJar)) {
    $mailDownload = "https://repo.maven.apache.org/maven2/com/icegreen/greenmail-standalone/$mailVersion/greenmail-standalone-$mailVersion.jar"
    Invoke-WebRequest -UseBasicParsing -Uri $mailDownload -OutFile $mailJar
    $mailChecksum = (Invoke-WebRequest -UseBasicParsing -Uri "$mailDownload.sha256").Content.Trim().Split(' ')[0]
    if ((Get-FileHash -LiteralPath $mailJar -Algorithm SHA256).Hash -ine $mailChecksum) {
        Remove-Item -LiteralPath $mailJar
        throw 'SMTP capture service checksum verification failed'
    }
}
$mailJava = (Get-Command java -ErrorAction Stop).Source
$mailArguments = @('-Dgreenmail.smtp.hostname=127.0.0.1', "-Dgreenmail.smtp.port=$SmtpPort",
    '-Dgreenmail.api.hostname=127.0.0.1', "-Dgreenmail.api.port=$ApiPort", '-Dgreenmail.auth.disabled',
    '-jar', ('"' + $mailJar + '"'))
$mailProcess = Start-Process -FilePath $mailJava -ArgumentList $mailArguments -WindowStyle Hidden -PassThru `
    -RedirectStandardOutput (Join-Path $mailCache 'stdout.log') -RedirectStandardError (Join-Path $mailCache 'stderr.log')
$mailProcess.Id | Set-Content -LiteralPath $mailPidPath
Write-Output "Local SMTP capture service started: PID $($mailProcess.Id), SMTP 127.0.0.1:$SmtpPort, API http://127.0.0.1:$ApiPort"
