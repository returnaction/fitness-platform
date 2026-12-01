#Requires -Version 7.4
[CmdletBinding(DefaultParameterSetName='Task')]
param(
    [Parameter(Mandatory, ParameterSetName='Task', Position=0)]
    [ValidatePattern('^[A-Za-z0-9_]+(?:[.-][A-Za-z0-9_]+)*$')]
    [string]$TaskId,
    [Parameter(Mandatory, ParameterSetName='Spec')]
    [ValidatePattern('^[0-9]+$')]
    [string]$Spec,
    [Parameter(ParameterSetName='Spec')]
    [switch]$Commit,
    [Parameter(ParameterSetName='Task')]
    [switch]$FromHostTests,
    [switch]$Preview
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$python = (Get-Command python.exe).Source
$taktBin = Split-Path (Get-Command takt.cmd).Source
$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
$machinePath = [Environment]::GetEnvironmentVariable('Path', 'Machine')
$searchPath = [Environment]::ExpandEnvironmentVariables("$machinePath;$userPath")
$settings = @{
    Path = "$searchPath;$taktBin;$(Split-Path $python)"
    USERPROFILE = [Environment]::GetFolderPath('UserProfile')
    APPDATA = [Environment]::GetFolderPath('ApplicationData')
    LOCALAPPDATA = [Environment]::GetFolderPath('LocalApplicationData')
}
if ($env:JAVA_HOME) { $settings.JAVA_HOME = $env:JAVA_HOME }

# Start a normal user process so nested Codex workers can provision their own
# runtime. TAKT still sets permissions individually for each workflow step.
if ($PSCmdlet.ParameterSetName -eq 'Spec') {
    $launchArgs = @('-X', 'utf8', 'scripts/run-specification.py', $Spec)
    if ($Commit) { $launchArgs += '--commit' }
} else {
    $launchArgs = @('-X', 'utf8', 'scripts/run-backend-task.py', $TaskId, '--implement')
    if ($FromHostTests) { $launchArgs += '--from-host-tests' }
}
if ($Preview) { $launchArgs += '--preview' }
$worker = Start-Process -FilePath $python -ArgumentList $launchArgs -WorkingDirectory $root `
    -UseNewEnvironment -Environment $settings -NoNewWindow -Wait -PassThru
exit $worker.ExitCode
