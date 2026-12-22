# Read only XZPlayback timing entries. The -LogPath option needs no device or Android SDK.
[CmdletBinding()]
param([string]$LogPath)

$ErrorActionPreference = 'Stop'
if ($LogPath) {
    $lines = Get-Content -LiteralPath $LogPath
} else {
    $adb = if ($env:ANDROID_HOME -and (Test-Path -LiteralPath "$env:ANDROID_HOME/platform-tools/adb.exe")) {
        "$env:ANDROID_HOME/platform-tools/adb.exe"
    } else { 'adb' }
    $lines = & $adb logcat -d -v brief -s XZPlayback:D
    if ($LASTEXITCODE -ne 0) { throw 'Could not read XZPlayback from adb logcat.' }
}

$rows = foreach ($line in $lines) {
    if ($line -notmatch '\broute=(cold|preparing|warm|resume|automatic|loop-fallback)\b') { continue }
    $row = @{ Route = $Matches[1] }
    foreach ($item in [regex]::Matches($line, '\b([a-zA-Z]+Ms)=(\d+)\b')) {
        $row[$item.Groups[1].Value] = [long]$item.Groups[2].Value
    }
    if ($row.ContainsKey('requestToStartMs')) { [pscustomobject]$row }
}

if (!$rows) {
    Write-Warning 'No playback timings. Use the debug APK and play or skip a track first.'
    return
}

# A warm or automatic transition prepared its file before this request.
# Never sum overlapping stages or interpret this as physical audio latency.
foreach ($group in ($rows | Group-Object Route)) {
    $metrics = @('requestToStartMs', 'focusMs', 'eqMs', 'startMs')
    if ($group.Name -eq 'cold') { $metrics += 'fileMs', 'mainWaitMs', 'setupMs', 'prepareMs' }
    foreach ($metric in $metrics) {
        $values = @($group.Group | ForEach-Object { $_.$metric } | Where-Object { $null -ne $_ } | Sort-Object)
        if (!$values.Count) { continue }
        [pscustomobject]@{
            Route = $group.Name
            Metric = $metric
            Count = $values.Count
            P50 = $values[[int][math]::Ceiling(0.50 * $values.Count) - 1]
            P95 = $values[[int][math]::Ceiling(0.95 * $values.Count) - 1]
            Max = $values[-1]
        }
    }
}
