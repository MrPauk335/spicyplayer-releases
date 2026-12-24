param(
    [string]$VersionName = "",
    [string]$Notes = "",
    [switch]$NoBump,
    [string]$Repo = "MrPauk335/spicyplayer-releases"
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$Proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$VerFile = Join-Path $Proj "version.properties"
$Apk = Join-Path $Proj "dist\SpicyPlayer.apk"
$Meta = Join-Path $Proj "dist\update.json"
$Bash = "C:\Program Files\Git\bin\bash.exe"

if (-not (Test-Path $VerFile)) {
    throw "Не найден $VerFile"
}

$curCode = 0
$curName = "2.0.0"
foreach ($line in Get-Content $VerFile -Encoding UTF8) {
    if ($line -match '^VERSION_CODE=(\d+)') { $curCode = [int]$Matches[1] }
    if ($line -match '^VERSION_NAME=(.+)$') { $curName = $Matches[1].Trim() }
}

if ($NoBump) {
    $newCode = $curCode
    $newName = if ($VersionName) { $VersionName } else { $curName }
} else {
    $newCode = $curCode + 1
    if (-not $VersionName) {
        $parts = $curName.Split('.')
        if ($parts.Count -eq 3 -and ($parts[2] -as [int]) -ne $null) {
            $suggested = "$($parts[0]).$($parts[1]).$([int]$parts[2] + 1)"
        } else {
            $suggested = "$curName.1"
        }
        $inputName = Read-Host "Новая версия (Enter = $suggested)"
        $newName = if ([string]::IsNullOrWhiteSpace($inputName)) { $suggested } else { $inputName.Trim() }
    } else {
        $newName = $VersionName.Trim()
    }
}

if (-not $Notes) {
    $inputNotes = Read-Host "Что нового в $newName (Enter = стандартный текст)"
    $Notes = if ([string]::IsNullOrWhiteSpace($inputNotes)) { "Обновление $newName" } else { $inputNotes.Trim() }
}

# Сохраняем version.properties (без BOM, LF)
$verText = "VERSION_CODE=$newCode`nVERSION_NAME=$newName`n"
[System.IO.File]::WriteAllText($VerFile, $verText, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "[1/4] Версия: v$newName (versionCode=$newCode)" -ForegroundColor Cyan

# Собираем APK тем же ключом keys/spicyplayer.p12
Write-Host "[2/4] Сборка SpicyPlayer.apk..." -ForegroundColor Cyan
$prevTime = if (Test-Path $Apk) { (Get-Item $Apk).LastWriteTime } else { [datetime]::MinValue }
& $Bash -c "cd '/d/Projects/SpicyPlayer' && bash build.sh"
if ($LASTEXITCODE -ne 0) { throw "build.sh завершился с ошибкой ($LASTEXITCODE)" }

$apkItem = Get-Item $Apk
if ($apkItem.LastWriteTime -le $prevTime) {
    throw "APK не обновился: $($apkItem.LastWriteTime)"
}

# Считаем SHA-256 и пишем dist/update.json
$sha = (Get-FileHash $Apk -Algorithm SHA256).Hash.ToLower()
$tag = "v$newName"
$dlUrl = "https://github.com/$Repo/releases/download/$tag/SpicyPlayer.apk"
$jsonObj = [ordered]@{
    versionCode = $newCode
    versionName = $newName
    url         = $dlUrl
    sha256      = $sha
    size        = $apkItem.Length
    notes       = $Notes
}
$jsonStr = $jsonObj | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText($Meta, $jsonStr, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "[3/4] Создан update.json (sha256=$($sha.Substring(0,12))..., $([math]::Round($apkItem.Length/1MB,2)) МБ)" -ForegroundColor Cyan

# Публикуем в GitHub Releases
Write-Host "[4/4] Публикация в https://github.com/$Repo/releases/tag/$tag ..." -ForegroundColor Cyan
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$null = & gh release view $tag --repo $Repo 2>&1
$releaseExists = ($LASTEXITCODE -eq 0)
$ErrorActionPreference = $prevEap
if ($releaseExists) {
    gh release upload $tag $Apk $Meta --repo $Repo --clobber
    if ($LASTEXITCODE -ne 0) { throw "Ошибка загрузки файлов в релиз $tag" }
    gh release edit $tag --repo $Repo --title "SpicyPlayer $newName" --notes $Notes --latest
} else {
    gh release create $tag $Apk $Meta --repo $Repo --title "SpicyPlayer $newName" --notes $Notes --latest
}
if ($LASTEXITCODE -ne 0) { throw "Ошибка публикации релиза $tag" }

Write-Host ""
Write-Host "ГОТОВО! Обновление опубликовано и скоро придет всем друзьям:" -ForegroundColor Green
Write-Host "  Страница релиза: https://github.com/$Repo/releases/latest"
Write-Host "  Прямой APK:      https://github.com/$Repo/releases/latest/download/SpicyPlayer.apk"
Write-Host "  Манифест:        https://github.com/$Repo/releases/latest/download/update.json"
