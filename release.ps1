# Builds a signed APK and publishes it as a GitHub release.
#   .\release.ps1 -Notes "What changed"            -> bumps 1.0.0 to 1.0.1
#   .\release.ps1 -Bump minor -Notes "New feature"  -> bumps 1.0.1 to 1.1.0
#   .\release.ps1 -NoBump -Notes "First release"    -> publishes the current version
# Phone download link (always the newest release):
#   https://github.com/tranquilbubbles7-ux/compressor/releases/latest/download/Compressor.apk
param(
    [string]$Notes = "",
    [ValidateSet("patch", "minor", "major")][string]$Bump = "patch",
    [switch]$NoBump
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not (Test-Path "keystore\keystore.properties")) {
    throw "keystore\keystore.properties is missing. Updates must be signed with the same key, so restore it from your backup."
}

# --- Version ---
$props = @{}
Get-Content version.properties | Where-Object { $_ -match "=" } | ForEach-Object {
    $k, $v = $_ -split "=", 2; $props[$k.Trim()] = $v.Trim()
}
$code = [int]$props["versionCode"]
$parts = $props["versionName"].Split(".") | ForEach-Object { [int]$_ }
if (-not $NoBump) {
    $code++
    switch ($Bump) {
        # Parentheses matter: in PowerShell "," binds tighter than "+".
        "major" { $parts = @(($parts[0] + 1), 0, 0) }
        "minor" { $parts = @($parts[0], ($parts[1] + 1), 0) }
        "patch" { $parts = @($parts[0], $parts[1], ($parts[2] + 1)) }
    }
    "versionCode=$code`nversionName=$($parts -join '.')`n" | Set-Content -NoNewline -Encoding ascii version.properties
}
$version = $parts -join "."
$tag = "v$version"
Write-Host "Releasing $tag (versionCode $code)"

# --- Build ---
# A leftover Gradle daemon can hold build files locked on Windows, so start from a fresh one.
& .\gradlew.bat --stop -q
& .\gradlew.bat assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) {
    git checkout -- version.properties  # undo the version bump
    throw "Build failed"
}
Copy-Item app\build\outputs\apk\release\app-release.apk Compressor.apk -Force

# --- Commit, tag, push ---
git add -A
git diff --cached --quiet
if ($LASTEXITCODE -ne 0) { git commit -q -m "Release $tag" }
git tag $tag
git push -q origin HEAD
git push -q origin $tag

# --- GitHub release ---
if ([string]::IsNullOrWhiteSpace($Notes)) { $Notes = "Compressor $tag" }
# Windows PowerShell drops inner double quotes when calling programs, so escape them.
gh release create $tag Compressor.apk --title "Compressor $tag" --notes $Notes.Replace('"', '\"')
if ($LASTEXITCODE -ne 0) { throw "gh release create failed" }

Write-Host ""
Write-Host "Published $tag"
Write-Host "Phone link: https://github.com/tranquilbubbles7-ux/compressor/releases/latest/download/Compressor.apk"
