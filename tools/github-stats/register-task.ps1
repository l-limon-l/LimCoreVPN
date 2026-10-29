# Registers the daily refresh of the GitHub profile cards on this PC (Task Scheduler, "LimCore GitHub stats",
# 07:30, also after a missed run). It runs make.py through Git Bash as the current user, so
# LIMCORE_SITE_UPLOAD_KEY comes from the user's environment; the log is %LOCALAPPDATA%\LimCore-github-stats.log.
$bash = "$env:ProgramFiles\Git\bin\bash.exe"
$script = (Join-Path $PSScriptRoot "make.py").Replace([char]92, [char]47)
$log = (Join-Path $env:LOCALAPPDATA "LimCore-github-stats.log").Replace([char]92, [char]47)
$action = New-ScheduledTaskAction -Execute $bash -Argument "-lc `"python '$script' > '$log' 2>&1`""
$trigger = New-ScheduledTaskTrigger -Daily -At 07:30
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -RunOnlyIfNetworkAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30)
Register-ScheduledTask -TaskName "LimCore GitHub stats" -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
"Registered: LimCore GitHub stats (daily 07:30)"
