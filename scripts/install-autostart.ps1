# One-time setup: starts VINIX every weekday at 09:10 (waking the PC from sleep if needed).
# Run it once from PowerShell:  powershell -ExecutionPolicy Bypass -File scripts\install-autostart.ps1
# Remove it again with scripts\uninstall-autostart.ps1.
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot 'start-vinix.ps1'
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Minimized -File `"$script`"" -WorkingDirectory (Split-Path -Parent $PSScriptRoot)
$trigger = New-ScheduledTaskTrigger -Weekly -DaysOfWeek Monday,Tuesday,Wednesday,Thursday,Friday -At 9:10AM
$settings = New-ScheduledTaskSettingsSet -WakeToRun -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew
# Interactive: the task runs while you are signed in to Windows, so the Upstox login page can open on your screen.
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName 'VINIX start 09:10' -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Force | Out-Null
Write-Host 'Done. VINIX will start at 09:10 on weekdays. Stay signed in to Windows (lock the screen, do not sign out) and keep the PC asleep, not shut down.'
Write-Host 'Test it now: Task Scheduler > "VINIX start 09:10" > Run, or run scripts\start-vinix.bat'
