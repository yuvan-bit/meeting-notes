param(
    [switch]$Uninstall,
    [int]$IntervalMinutes = 30
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if (-not $root) { $root = (Get-Location).Path }
$taskName = "MeetingNotesCloudAgent"
$notifyTaskName = "MeetingNotesNotifyListener"
$chatTaskName = "MeetingNotesChatAgent"
$ollamaTaskName = "OllamaKeepAlive"
$keepaliveDir = Join-Path $env:LOCALAPPDATA "MeetingNotes"
$keepaliveTarget = Join-Path $keepaliveDir "ollama-keepalive.vbs"
$oldKeepaliveTarget = Join-Path $keepaliveDir "ollama-keepalive.cmd"

function Remove-OllamaKeepAlive {
    Stop-ScheduledTask -TaskName $ollamaTaskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $ollamaTaskName -Confirm:$false -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $keepaliveTarget -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $oldKeepaliveTarget -Force -ErrorAction SilentlyContinue
}

if ($Uninstall) {
    Stop-ScheduledTask -TaskName $notifyTaskName -ErrorAction SilentlyContinue
    Stop-ScheduledTask -TaskName $chatTaskName -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $notifyTaskName -Confirm:$false -ErrorAction SilentlyContinue
    Unregister-ScheduledTask -TaskName $chatTaskName -Confirm:$false -ErrorAction SilentlyContinue
    Remove-OllamaKeepAlive
    Write-Host "Removed scheduled tasks '$taskName', '$notifyTaskName' and '$chatTaskName'."
    exit 0
}

Remove-OllamaKeepAlive

$pythonw = Join-Path $root ".venv\Scripts\pythonw.exe"
if (-not (Test-Path -LiteralPath $pythonw)) {
    throw "Missing pythonw: $pythonw"
}

$action = New-ScheduledTaskAction -Execute $pythonw -Argument "-m app.cloud_agent run --once" -WorkingDirectory $root
$logon = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$repeat = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes $IntervalMinutes)
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger @($logon, $repeat) -Settings $settings -Principal $principal -Description "Meeting notes cloud agent: pull untranscribed audio every $IntervalMinutes minutes and process it when the PC is idle" -Force | Out-Null

Stop-ScheduledTask -TaskName $notifyTaskName -ErrorAction SilentlyContinue
$notifyAction = New-ScheduledTaskAction -Execute $pythonw -Argument "-m app.notify_listener" -WorkingDirectory $root
$notifySettings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -RestartCount 5 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $notifyTaskName -Action $notifyAction -Trigger @($logon) -Settings $notifySettings -Principal $principal -Description "Meeting notes push listener: wait for server notifications and trigger the agent" -Force | Out-Null
Start-ScheduledTask -TaskName $notifyTaskName

Stop-ScheduledTask -TaskName $chatTaskName -ErrorAction SilentlyContinue
$chatAction = New-ScheduledTaskAction -Execute $pythonw -Argument "-m app.chat_agent run" -WorkingDirectory $root
$chatSettings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -RestartCount 5 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $chatTaskName -Action $chatAction -Trigger @($logon) -Settings $chatSettings -Principal $principal -Description "Chat-to-todo agent: long-poll inbox batches and extract todos with the local model" -Force | Out-Null
Start-ScheduledTask -TaskName $chatTaskName

Write-Host "Registered scheduled task '$taskName' (pull check every $IntervalMinutes minutes)."
Write-Host "Registered scheduled task '$notifyTaskName' (long-poll push listener at logon)."
Write-Host "Registered scheduled task '$chatTaskName' (chat-to-todo agent at logon)."
Write-Host "Removed legacy '$ollamaTaskName'; Ollama starts only when a job is ready."
Write-Host "Python: $pythonw"
Write-Host "Uninstall: powershell -ExecutionPolicy Bypass -File tools\install_agent_task.ps1 -Uninstall"
