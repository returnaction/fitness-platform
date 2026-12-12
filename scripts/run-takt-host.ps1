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
    [switch]$Preview,
    [switch]$Doctor,
    [switch]$Resume,
    [string]$Model
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$python = (Get-Command python.exe).Source
$taktBin = if (Get-Command takt.cmd -ErrorAction SilentlyContinue) { Split-Path (Get-Command takt.cmd).Source }
$flutterBin = if (Get-Command flutter.bat -ErrorAction SilentlyContinue) { Split-Path (Get-Command flutter.bat).Source }
$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
$machinePath = [Environment]::GetEnvironmentVariable('Path', 'Machine')
$searchPath = [Environment]::ExpandEnvironmentVariables("$machinePath;$userPath")
$settings = @{
    Path = (@((Split-Path $python), $taktBin, $flutterBin, $searchPath) | Where-Object { $_ }) -join ';'
    USERPROFILE = [Environment]::GetFolderPath('UserProfile')
    APPDATA = [Environment]::GetFolderPath('ApplicationData')
    LOCALAPPDATA = [Environment]::GetFolderPath('LocalApplicationData')
}
foreach ($key in 'JAVA_HOME','FLUTTER_ROOT','PUB_CACHE','ANDROID_HOME','ANDROID_SDK_ROOT') {
    $value = [Environment]::GetEnvironmentVariable($key)
    if ($value) { $settings[$key] = $value }
}
if ($Model) { $settings.TAKT_TASK_MODEL = $Model }

# Start a normal user process so nested Codex workers can provision their own
# runtime. TAKT still sets permissions individually for each workflow step.
if ($PSCmdlet.ParameterSetName -eq 'Spec') {
    $launchArgs = @('-X', 'utf8', 'scripts/run-specification.py', $Spec)
    if ($Commit) { $launchArgs += '--commit' }
} else {
    $launchArgs = @('-X', 'utf8', 'scripts/run-task.py', $TaskId, '--implement')
    if ($FromHostTests) { $launchArgs += '--from-host-tests' }
}
if ($Doctor) { $launchArgs += '--doctor' }
if ($Resume) { $launchArgs += '--resume' }
if ($Preview) { $launchArgs += '--preview' }
$worker = Start-Process -FilePath $python -ArgumentList $launchArgs -WorkingDirectory $root `
    -UseNewEnvironment -Environment $settings -NoNewWindow -Wait -PassThru
exit $worker.ExitCode
