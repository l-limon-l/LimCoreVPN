# Registers the daily rebuild of the routing rule-sets on this PC (Task Scheduler, "LimCore routing",
# 07:00, also after a missed run): ours, itdoginfo and Re:filter. It runs publish.sh through Git Bash as the current user, so
# LIMCORE_SITE_UPLOAD_KEY comes from the user's environment; the log is %LOCALAPPDATA%\LimCore-routing.log.
$bash = "$env:ProgramFiles\Git\bin\bash.exe"
$script = (Join-Path $PSScriptRoot "publish.sh").Replace([char]92, [char]47)
$log = (Join-Path $env:LOCALAPPDATA "LimCore-routing.log").Replace([char]92, [char]47)
$action = New-ScheduledTaskAction -Execute $bash -Argument "-lc `"'$script' > '$log' 2>&1`""
$trigger = New-ScheduledTaskTrigger -Daily -At 07:00
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -RunOnlyIfNetworkAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30)
Register-ScheduledTask -TaskName "LimCore routing" -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
"Registered: LimCore routing (daily 07:00)"
