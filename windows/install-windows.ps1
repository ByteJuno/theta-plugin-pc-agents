<#
.SYNOPSIS
  Install and configure Theta PC Agents Bridge on Windows (Tailscale + Codex + Antigravity).
#>
param(
  [int]$Port = 4590,
  [string]$DefaultCwd = "$env:USERPROFILE",
  [switch]$ViaPcBridge,
  [string]$PcBridgeSerial = "127.0.0.1:18583",
  [switch]$AllowLan,
  [switch]$RotateToken,
  [switch]$SkipFirewall,
  [switch]$SkipAutostart,
  [switch]$ShowPairingLink,
  [switch]$StartNow
)

$ErrorActionPreference = "Stop"

Write-Host "== Theta PC Agents Bridge (Windows Setup) ==" -ForegroundColor Cyan

if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
  throw "Node.js 20+ is required. Install from https://nodejs.org/ and re-run."
}
if (-not (Get-Command npm -ErrorAction SilentlyContinue)) {
  throw "npm is required alongside Node.js."
}

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ScriptDir

Write-Host "[1/5] Installing bridge dependencies..."
npm install --omit=dev | Out-Host

$ConfigDir = Join-Path $env:USERPROFILE ".theta-pc-agents"
$ConfigPath = Join-Path $ConfigDir "config.json"
New-Item -ItemType Directory -Force -Path $ConfigDir | Out-Null

$ExistingToken = ""
if ((Test-Path $ConfigPath) -and (-not $RotateToken)) {
  try {
    $ExistingRaw = (Get-Content $ConfigPath -Raw -Encoding UTF8).TrimStart([char]0xFEFF)
    $Existing = $ExistingRaw | ConvertFrom-Json
    $ExistingToken = [string]$Existing.token
  } catch {
    $ExistingToken = ""
  }
}

if ([string]::IsNullOrWhiteSpace($ExistingToken)) {
  $Bytes = New-Object byte[] 32
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($Bytes)
  $Token = ($Bytes | ForEach-Object { $_.ToString("x2") }) -join ""
} else {
  $Token = $ExistingToken
}

function Find-CodexBinary {
  $Cmd = Get-Command codex -ErrorAction SilentlyContinue
  if ($Cmd) { return $Cmd.Source }
  $Candidates = @()
  if ($env:APPDATA) { $Candidates += (Join-Path $env:APPDATA "npm\codex.cmd") }
  if ($env:LOCALAPPDATA) {
    $Candidates += (Join-Path $env:LOCALAPPDATA "Programs\OpenAI\Codex\bin\codex.exe")
    $Candidates += (Join-Path $env:LOCALAPPDATA "Programs\codex\codex.exe")
  }
  $VscodeExt = Join-Path $env:USERPROFILE ".vscode\extensions"
  if (Test-Path $VscodeExt) {
    Get-ChildItem -Path $VscodeExt -Directory -Filter "openai.chatgpt-*" -ErrorAction SilentlyContinue |
      Sort-Object Name -Descending |
      ForEach-Object { $Candidates += (Join-Path $_.FullName "bin\windows-x86_64\codex.exe") }
  }
  try {
    $Pkg = Get-AppxPackage -Name "OpenAI.Codex" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($Pkg -and $Pkg.InstallLocation) {
      $Candidates += (Join-Path $Pkg.InstallLocation "app\resources\codex.exe")
      $Candidates += (Join-Path $Pkg.InstallLocation "resources\codex.exe")
    }
  } catch {
    # ignore Appx query errors
  }
  foreach ($C in $Candidates) {
    if ($C -and (Test-Path $C -PathType Leaf)) { return $C }
  }
  return ""
}

function Find-AgyBinary {
  $Cmd = Get-Command agy -ErrorAction SilentlyContinue
  if ($Cmd) { return $Cmd.Source }
  $Candidates = @()
  if ($env:LOCALAPPDATA) {
    $Candidates += (Join-Path $env:LOCALAPPDATA "agy\bin\agy.exe")
    $Candidates += (Join-Path $env:LOCALAPPDATA "Programs\Antigravity\resources\app\bin\agy.exe")
  }
  $Candidates += (Join-Path $env:USERPROFILE ".local\bin\agy.exe")
  foreach ($C in $Candidates) {
    if ($C -and (Test-Path $C -PathType Leaf)) { return $C }
  }
  return ""
}

$CodexBin = Find-CodexBinary
$AgyBin = Find-AgyBinary

$TailscaleIp = ""
if (Get-Command tailscale -ErrorAction SilentlyContinue) {
  try {
    $TailscaleIp = (tailscale ip -4 | Select-Object -First 1).Trim()
  } catch {
    $TailscaleIp = ""
  }
}

$AdbBin = ""
$AdbCmd = Get-Command adb -ErrorAction SilentlyContinue
if ($AdbCmd) {
  $AdbBin = $AdbCmd.Source
} elseif ($env:LOCALAPPDATA) {
  $CandidateAdb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
  if (Test-Path $CandidateAdb) { $AdbBin = $CandidateAdb }
}

if ($ViaPcBridge -and [string]::IsNullOrWhiteSpace($AdbBin)) {
  Write-Warning "adb.exe was not found in PATH or Android SDK platform-tools. Install Android Platform-Tools before using -ViaPcBridge."
}

$Config = [ordered]@{
  host = if ($ViaPcBridge) { "127.0.0.1" } else { "0.0.0.0" }
  port = $Port
  token = $Token
  allowLan = [bool]$AllowLan
  viaPcBridge = [bool]$ViaPcBridge
  pcBridgeAdbSerial = $PcBridgeSerial
  codexBin = $CodexBin
  defaultRoots = @($DefaultCwd)
  acpProfiles = @(
    [ordered]@{
      id = "agy"
      name = "Antigravity"
      command = if ($AgyBin) { $AgyBin } else { "agy" }
      args = @("acp", "--stdio")
    }
  )
}

Write-Host "[2/5] Writing config to $ConfigPath..."
$ConfigJson = $Config | ConvertTo-Json -Depth 5
[System.IO.File]::WriteAllText($ConfigPath, $ConfigJson + [Environment]::NewLine, [System.Text.UTF8Encoding]::new($false))

if ($ViaPcBridge) {
  Write-Host "[3/5] PC Bridge mode enabled: bound to 127.0.0.1 only, no firewall rule needed."
} elseif (-not $SkipFirewall) {
  Write-Host "[3/5] Configuring Windows Firewall (Tailscale CGNAT 100.64.0.0/10)..."
  $RuleName = "Theta PC Agents Bridge (TCP $Port)"
  try {
    Remove-NetFirewallRule -DisplayName $RuleName -ErrorAction SilentlyContinue | Out-Null
    $RemoteAddr = if ($AllowLan) { @("100.64.0.0/10", "LocalSubnet") } else { @("100.64.0.0/10") }
    New-NetFirewallRule -DisplayName $RuleName -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port -RemoteAddress $RemoteAddr | Out-Null
  } catch {
    Write-Warning "Could not add firewall rule (run PowerShell as Administrator to apply): $($_.Exception.Message)"
  }
} else {
  Write-Host "[3/5] Skipping firewall rule."
}

if (-not $SkipAutostart) {
  Write-Host "[4/5] Registering login startup task ThetaPcAgentsBridge..."
  try {
    $NodePath = (Get-Command node).Source
    $BridgePath = Join-Path $ScriptDir "theta-win-bridge.mjs"
    $Action = New-ScheduledTaskAction -Execute $NodePath -Argument "`"$BridgePath`" --config `"$ConfigPath`"" -WorkingDirectory $ScriptDir
    $Trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
    $Settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    Register-ScheduledTask -TaskName "ThetaPcAgentsBridge" -Action $Action -Trigger $Trigger -Settings $Settings -Force | Out-Null
  } catch {
    Write-Warning "Could not register Scheduled Task: $($_.Exception.Message)"
  }
} else {
  Write-Host "[4/5] Skipping startup task."
}

$LanIp = ""
if ($AllowLan -and !$ViaPcBridge -and !$TailscaleIp) {
  # Only advertise a private address on the default route when LAN was explicitly enabled.
  try {
    $LanIp = Get-NetIPConfiguration -ErrorAction Stop |
      Where-Object { $_.IPv4DefaultGateway -and $_.NetAdapter.Status -eq "Up" } |
      Sort-Object { $_.NetIPv4Interface.InterfaceMetric } |
      ForEach-Object { $_.IPv4Address.IPAddress } |
      Where-Object { $_ -match '^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)' } |
      Select-Object -First 1
  } catch {
    Write-Warning "Automatic LAN address detection unavailable."
  }
}
$ConnectHost = if ($ViaPcBridge) { "127.0.0.1" } elseif ($TailscaleIp) { $TailscaleIp } elseif ($LanIp) { $LanIp } else { "" }
$ConnectUrl = if ($ConnectHost) { "http://${ConnectHost}:$Port" } else { "" }
$PairPayload = [ordered]@{
  name = $env:COMPUTERNAME
  url = $ConnectUrl
  token = $Token
  defaultCwd = $DefaultCwd
} | ConvertTo-Json -Compress
$PairBytes = [System.Text.Encoding]::UTF8.GetBytes($PairPayload)
$PairB64 = [Convert]::ToBase64String($PairBytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
$PairUri = "theta-pc://pair?v=1&data=$PairB64"

Write-Host "[5/5] Summary:" -ForegroundColor Green
Write-Host "  Mode            : $(if ($ViaPcBridge) { "PC Bridge TLS tunnel (adb reverse on $PcBridgeSerial)" } else { "Direct (Tailscale or enabled LAN)" })"
Write-Host "  Codex CLI       : $(if ($CodexBin) { $CodexBin } else { 'NOT FOUND' })"
Write-Host "  Antigravity CLI : $(if ($AgyBin) { $AgyBin } else { 'NOT FOUND' })"
if ($ViaPcBridge) {
  Write-Host "  ADB CLI         : $(if ($AdbBin) { $AdbBin } else { 'NOT FOUND' })"
} else {
  Write-Host "  Tailscale IPv4  : $(if ($TailscaleIp) { $TailscaleIp } else { 'NOT DETECTED' })"
}
Write-Host "  Bridge URL      : $ConnectUrl"
if (-not $CodexBin -or -not $AgyBin) {
  Write-Host ""
  Write-Host "Missing CLI tools detected (desktop GUI apps alone do not always expose CLIs):" -ForegroundColor Yellow
  if (-not $CodexBin) {
    Write-Host "  Install Codex CLI       : npm install -g @openai/codex"
  }
  if (-not $AgyBin) {
    Write-Host "  Install Antigravity CLI : irm https://antigravity.google/cli/install.ps1 | iex"
  }
  Write-Host "  After installing, re-run this script to refresh config.json paths."
}
Write-Host ""
if (!$ConnectHost) {
  Write-Warning "No reachable address. Connect Tailscale and rerun, or rerun with -AllowLan on a trusted private LAN."
} else {
  Write-Host "Theta > PC Agents > Scan QR. Keep this pairing code private." -ForegroundColor Yellow
  $PairUri | node (Join-Path $ScriptDir "pair-qr.mjs")
  if ($LASTEXITCODE -ne 0) { $ShowPairingLink = $true }
}
if ($ShowPairingLink -and $ConnectHost) {
  Write-Host "Private pairing link for Theta > PC Agents > Paste code:" -ForegroundColor Yellow
  Write-Host $PairUri
}
Write-Host ""
Write-Host "Manual start command:"
Write-Host "  node `"$ScriptDir\theta-win-bridge.mjs`" --config `"$ConfigPath`""

if ($StartNow) {
  Write-Host "Starting bridge in foreground (Ctrl+C to stop)..." -ForegroundColor Cyan
  node (Join-Path $ScriptDir "theta-win-bridge.mjs") --config $ConfigPath
}
