[CmdletBinding()]
param([string]$Msi)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if (-not $IsWindows) { throw 'Run the installed MSI smoke test on Windows using PowerShell 7.' }
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$output = [IO.Path]::GetFullPath("$root/desktopApp/build/windows")
if (-not $Msi) {
    $installers = @(Get-ChildItem "$output/*.msi")
    if ($installers.Count -ne 1) { throw 'Pass -Msi when there is not exactly one installer.' }
    $Msi = $installers[0].FullName
}
$Msi = (Resolve-Path $Msi).Path
$smoke = Join-Path $output 'smoke'
New-Item -ItemType Directory -Force $smoke | Out-Null
# A distinct install location and profile keep this check away from real notes.
$install = Join-Path $smoke 'installed app'
$profile = "$smoke/profile"
$saved = @{}
foreach ($key in @('APPDATA', 'LOCALAPPDATA', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'VIVE_UV',
        'VIVENOTES_AOT_CACHE')) {
    $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
}
$ownedProcesses = [Collections.Generic.HashSet[int]]::new()
$installed = $false

# Every process running a launcher of this installation: the jpackage launcher forks another copy of
# itself to host the JVM, and a launch without its build's start-up cache hands over to the recording
# launcher, vivenotes-aot.exe (desktop/aot). The installation's folder is this check's own.
function Get-InstalledAppProcesses {
    $prefix = [IO.Path]::GetFullPath($install).TrimEnd('\') + '\'
    @(Get-CimInstance Win32_Process | Where-Object {
        $_.ExecutablePath -and $_.ExecutablePath.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)
    })
}

# Opens the installed app with --debug and returns the process that shows its window.
function Open-InstalledApp([string]$Name) {
    $launch = Start-Process $exe -ArgumentList '--debug' -WorkingDirectory $smoke -PassThru `
        -RedirectStandardOutput "$smoke/$Name.log" -RedirectStandardError "$smoke/$Name-error.log"
    [void]$ownedProcesses.Add($launch.Id)
    $deadline = (Get-Date).AddSeconds(90)
    do {
        Start-Sleep -Milliseconds 250
        foreach ($candidate in Get-InstalledAppProcesses) {
            [void]$ownedProcesses.Add([int]$candidate.ProcessId)
            $process = Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue
            if ($null -ne $process -and $process.MainWindowHandle -ne 0 -and $process.MainWindowTitle -eq 'Vive Notes') {
                # Retain a handle before the process exits so .NET can read its exit status.
                $null = $process.Handle
                return [pscustomobject]@{ Launch = $launch; Window = $process; Path = $candidate.ExecutablePath }
            }
        }
    } until ((Get-Date) -gt $deadline)
    throw "Installed app did not show the Vive Notes window ($Name)."
}

# Closes the window and waits until no process of the installation is left: a recording launch's JVM
# writes the start-up cache after its window has gone.
function Close-InstalledApp($Opened, [string]$Name) {
    if (-not $Opened.Window.CloseMainWindow()) { throw "Cannot close the installed app window ($Name)." }
    # A recording launch's JVM ends once it has written the cache, about 100 MB.
    if (-not $Opened.Window.WaitForExit(120000) -or -not $Opened.Launch.WaitForExit(30000)) {
        throw "Installed app did not close cleanly ($Name)."
    }
    if ($Opened.Window.ExitCode -ne 0 -or $Opened.Launch.ExitCode -ne 0) {
        throw "Installed app failed (${Name}: JVM=$($Opened.Window.ExitCode), launcher=$($Opened.Launch.ExitCode))."
    }
    $deadline = (Get-Date).AddSeconds(120)
    while (@(Get-InstalledAppProcesses).Count -gt 0) {
        if ((Get-Date) -gt $deadline) { throw "The installed app's processes did not end ($Name)." }
        Start-Sleep -Milliseconds 250
    }
    $log = (Get-Content "$smoke/$Name.log", "$smoke/$Name-error.log" -Raw) -join "`n"
    if ($log -match 'Exception in thread|UnsatisfiedLinkError|NoClassDefFoundError|VerifyError') {
        throw "Installed app reported an error. See $smoke/$Name-error.log."
    }
    $log
}

try {
    $result = Start-Process msiexec.exe -ArgumentList @('/i', "`"$Msi`"", '/qn', '/norestart',
        "INSTALLDIR=`"$install`"", '/L*v', "`"$smoke/install.log`"") -PassThru -Wait
    if ($result.ExitCode -notin @(0, 3010)) { throw "MSI installation failed ($($result.ExitCode))." }
    $installed = $true
    $exe = Join-Path $install 'Vive Notes.exe'
    $recorder = Join-Path $install 'vivenotes-aot.exe'
    foreach ($launcher in @($exe, $recorder)) {
        if (-not (Test-Path $launcher)) { throw "Installed launcher missing: $launcher" }
    }
    if (-not (Test-Path "$install/runtime/bin/java.exe")) { throw 'The runtime lacks the java.exe that writes the start-up cache.' }
    $shell = New-Object -ComObject WScript.Shell
    $shortcuts = @(foreach ($folder in @('Programs', 'Desktop')) {
        Get-ChildItem ([Environment]::GetFolderPath($folder)) -Filter '*.lnk' -Recurse -ErrorAction SilentlyContinue |
            ForEach-Object { $shell.CreateShortcut($_.FullName).TargetPath }
    })
    if (@($shortcuts | Where-Object { $_ -eq $exe }).Count -eq 0) { throw 'The installer made no shortcut to the app.' }
    if (@($shortcuts | Where-Object { $_ -eq $recorder }).Count -ne 0) { throw 'The recording launcher got a shortcut.' }
    $uv = "$install/app/resources/bin/uv.exe"
    $uvVersion = & $uv --version
    if ($LASTEXITCODE -ne 0 -or $uvVersion -notmatch '^uv 0\.12\.19\b') { throw 'Bundled uv does not run.' }
    $env:APPDATA = "$profile/Roaming"
    $env:LOCALAPPDATA = "$profile/Local"
    $env:JAVA_TOOL_OPTIONS = '-Dskiko.renderApi=SOFTWARE'
    $env:_JAVA_OPTIONS = $null
    $env:JDK_JAVA_OPTIONS = $null
    $env:VIVE_UV = $null
    $env:VIVENOTES_AOT_CACHE = $null
    $notes = "$env:APPDATA/ViveNotes"
    New-Item -ItemType Directory -Force "$notes/math_engine" | Out-Null
    New-Item -ItemType File -Force "$notes/math_engine/removed" | Out-Null
    'deletedFormulaModels=UniMerNetSmall' | Set-Content "$notes/ai.properties" -Encoding ascii

    # The first launch of a build has no start-up cache: it hands over to the recording launcher,
    # whose JVM writes the cache once its window has closed.
    $first = Open-InstalledApp 'app'
    if ($first.Path -ne $recorder) { throw "The first launch was not recorded: its window ran in $($first.Path)." }
    Start-Sleep -Seconds 5
    if (-not (Test-Path "$notes/notes.db")) { throw 'Installed app did not create its production SQLite database.' }
    $log = Close-InstalledApp $first 'app'
    if ($log -notmatch 'recording launch 1 started' -or $log -notmatch 'recording the start-up cache') {
        throw "The first launch did not hand over to the recording launcher. See $smoke/app.log."
    }
    $aot = "$env:LOCALAPPDATA/ViveNotes/Cache/aot"
    $caches = @(Get-ChildItem $aot -Filter '*.aot' -ErrorAction SilentlyContinue)
    if ($caches.Count -ne 1 -or $caches[0].Length -lt 10MB -or @(Get-ChildItem $aot -Filter '*.config').Count -ne 0) {
        throw "The recording launch wrote no complete start-up cache in $aot."
    }

    # Later launches of the build map it.
    $second = Open-InstalledApp 'app-cached'
    if ($second.Path -ne $exe) { throw "The second launch ran $($second.Path), not the app's launcher." }
    $log = Close-InstalledApp $second 'app-cached'
    if ($log -notmatch 'start-up cache in use') { throw "The second launch did not map the start-up cache. See $smoke/app-cached.log." }
    'WINDOWS_MSI_SMOKE_OK' | Set-Content "$smoke/result.log"
} finally {
    foreach ($processId in $ownedProcesses) {
        $remaining = Get-Process -Id $processId -ErrorAction SilentlyContinue
        if ($null -ne $remaining -and -not $remaining.HasExited) { Stop-Process -Id $processId -Force }
    }
    foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    if ($installed) {
        $result = Start-Process msiexec.exe -ArgumentList @('/x', "`"$Msi`"", '/qn', '/norestart',
            '/L*v', "`"$smoke/uninstall.log`"") -PassThru -Wait
        if ($result.ExitCode -notin @(0, 3010)) { throw "MSI uninstall failed ($($result.ExitCode))." }
        if (Test-Path "$install/Vive Notes.exe") { throw 'MSI uninstall left the application installed.' }
        if (-not (Test-Path "$profile/Roaming/ViveNotes/notes.db")) { throw 'Uninstall removed user notes.' }
    }
}
