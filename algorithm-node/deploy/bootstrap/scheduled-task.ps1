$ErrorActionPreference = 'Stop'
$name = $env:SF_TASK_NAME
$existing = Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue
if ($existing -and $existing.Description -ne $env:SF_TASK_OWNER) {
    throw "Scheduled task $name belongs to another installation."
}
$action = New-ScheduledTaskAction -Execute $env:SF_TASK_EXE -Argument $env:SF_TASK_ARGS
$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName $name -Description $env:SF_TASK_OWNER -Action $action -Trigger $trigger -User $user -Settings $settings -Force | Out-Null
Start-ScheduledTask -TaskName $name
