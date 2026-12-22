param(
    [switch]$Yes,
    [string]$Proxy = "http://127.0.0.1:7897"
)
# QPlay 一键发版脚本（见 docs/BUILD_HANDOVER.md §3）
#   用法（须先取得用户确认发版！）：
#     powershell -ExecutionPolicy Bypass -File tools\release.ps1            # 只做预检并提示
#     powershell -ExecutionPolicy Bypass -File tools\release.ps1 -Yes       # 真正发版
#   自动完成：预检(版本/CHANGELOG/README/工作区/tag) → push master + tag → 等 GitHub Actions
#             → 从 GitHub Release 下载 APK+sha256 并校验 → 建/复用 Gitee Release 并 attach
#             → 复制 APK 到仓库根目录并打印 sha256。
#   要求：GitHub Actions Secrets 里配了 GITEE_TOKEN（否则 CI 不会镜像到 Gitee，本脚本会兜底补挂）。
$ErrorActionPreference = "Continue"

function Fail([string]$msg) {
    Write-Host "ERROR: $msg" -ForegroundColor Red
    exit 1
}

$repo = Split-Path -Parent $PSScriptRoot
Set-Location $repo

# ---------- 1. 预检 ----------
$gradle = Get-Content "source\app\build.gradle.kts" -Raw
$nameMatch = [regex]::Match($gradle, 'versionName\s*=\s*"([^"]+)"')
$codeMatch = [regex]::Match($gradle, 'versionCode\s*=\s*(\d+)')
if (-not $nameMatch.Success -or -not $codeMatch.Success) { Fail "读不到 versionName / versionCode" }
$ver = $nameMatch.Groups[1].Value
$code = $codeMatch.Groups[1].Value
$tag = "v$ver"

$cl = Get-Content "source\CHANGELOG-zh.md" -Raw -Encoding UTF8
if ($cl.IndexOf("# QPlay $ver") -lt 0) { Fail "CHANGELOG-zh.md 顶部没有 '# QPlay $ver' 条目（先写 CHANGELOG）" }
$start = $cl.IndexOf("# QPlay $ver")
$next = $cl.IndexOf("`n# QPlay ", $start + 1)
if ($next -lt 0) { $next = $cl.Length }
$notes = $cl.Substring($start, $next - $start).Trim()
$readme = Get-Content "README.md" -Raw -Encoding UTF8
if ($readme.IndexOf($ver) -lt 0) { Write-Host "WARN: README.md 里没找到版本号 $ver（建议同步「当前版本」行）" -ForegroundColor Yellow }

$status = git status --porcelain
if ($status) { Fail ("工作区不干净（先 commit 再发版）：" + ($status -join "; ")) }
$branch = (git rev-parse --abbrev-ref HEAD).Trim()
if ($branch -ne "master") { Fail "当前分支是 $branch，发版只在 master 上做" }
$existingTag = git tag -l $tag
if ($existingTag) { Fail "本地已存在 tag $tag（换版本号或先处理旧 tag）" }

Write-Host "待发布：$tag（versionCode $code）"
Write-Host "CHANGELOG 顶部条目长度：$($notes.Length) 字符"
if (-not $Yes) {
    Write-Host "这是预检模式。取得用户确认后加 -Yes 才真正发版：" -ForegroundColor Yellow
    Write-Host "  powershell -ExecutionPolicy Bypass -File tools\release.ps1 -Yes"
    exit 0
}

# ---------- 凭据 ----------
$ghCred = Get-Content "$env:USERPROFILE\.git-credentials" -ErrorAction SilentlyContinue |
    Where-Object { $_ -match 'github\.com' } | Select-Object -First 1
if (-not $ghCred) { Fail "~/.git-credentials 里没有 github.com 凭据" }
$ghToken = ([uri]$ghCred).UserInfo.Split(':')[1]
$ghHeaders = @{ Authorization = "Bearer $ghToken"; "User-Agent" = "qplay-release"; Accept = "application/vnd.github+json" }
$ghApi = "https://api.github.com/repos/deku772/QPlay"

$gtCred = Get-Content "$env:USERPROFILE\.git-credentials" -ErrorAction SilentlyContinue |
    Where-Object { $_ -match 'gitee\.com' } | Select-Object -First 1
if (-not $gtCred) { Fail "~/.git-credentials 里没有 gitee.com 凭据" }
$gtToken = ([uri]$gtCred).UserInfo.Split(':')[1]
$gApi = "https://gitee.com/api/v5/repos/deku772/QPlay"

# ---------- 2. push master + tag ----------
function PushWithProxy([string]$remote, [string]$ref) {
    $proxyArg = "http.proxy=$Proxy"
    git -c $proxyArg push $remote $ref 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        git push $remote $ref 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { Fail "push $remote $ref 失败（代理与直连都失败）" }
    }
}

git push gitee master 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Fail "push gitee master 失败" }
PushWithProxy "origin" "master"

git tag $tag 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Fail "创建 tag $tag 失败" }
PushWithProxy "origin" $tag
git push gitee $tag 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { Fail "push gitee $tag 失败" }
Write-Host "已推送 master + $tag（origin + gitee）"

# ---------- 3. 等 GitHub Actions ----------
function Wait-Actions([string]$tagName, [int]$maxPolls) {
    $runId = $null
    for ($i = 0; $i -lt 24; $i++) {
        try {
            $runs = Invoke-RestMethod -Uri "$ghApi/actions/runs?per_page=20" -Headers $ghHeaders
            $hit = $runs.workflow_runs |
                Where-Object { $_.head_branch -eq $tagName -and $_.name -eq 'Release build (main)' } |
                Select-Object -First 1
            if ($hit) { $runId = $hit.id; break }
        } catch { }
        Start-Sleep -Seconds 5
    }
    if (-not $runId) { Fail "没等到 tag $tagName 的 Actions 运行（去 Actions 页面看看）" }
    Write-Host "Actions run id=$runId，等待完成…"
    $r = $null
    for ($i = 0; $i -lt $maxPolls; $i++) {
        try {
            $r = Invoke-RestMethod -Uri "$ghApi/actions/runs/$runId" -Headers $ghHeaders
            if ($r.status -eq 'completed') { break }
        } catch { }
        Start-Sleep -Seconds 15
    }
    if ($null -eq $r -or $r.status -ne 'completed') { Fail "Actions 超时未完成: https://github.com/deku772/QPlay/actions/runs/$runId" }
    if ($r.conclusion -ne 'success') { Fail "Actions 失败: conclusion=$($r.conclusion) $($r.html_url)" }
    Write-Host "Actions 成功: $($r.html_url)"
}

Wait-Actions $tag 90

# ---------- 4. GitHub Release 产物下载 + sha256 校验 ----------
try {
    $rel = Invoke-RestMethod -Uri "$ghApi/releases/tags/$tag" -Headers $ghHeaders
} catch {
    Fail "GitHub Release $tag 不存在或查不到（Actions 成功但 Release 未生成？）"
}
$apkAsset = $rel.assets | Where-Object { $_.name -like 'QPlay-*.apk' -and $_.name -notlike '*.sha256' } | Select-Object -First 1
$shaAsset = $rel.assets | Where-Object { $_.name -like '*.apk.sha256' } | Select-Object -First 1
if (-not $apkAsset -or -not $shaAsset) { Fail "GitHub Release $tag 缺少 APK/sha256 附件" }

New-Item -ItemType Directory -Force -Path ".temp" | Out-Null
$apkPath = Join-Path ".temp" $apkAsset.name
$shaPath = Join-Path ".temp" $shaAsset.name
if (-not (Test-Path $apkPath) -or (Get-Item $apkPath).Length -ne $apkAsset.size) {
    curl.exe -sS -x $Proxy -L -o $apkPath $apkAsset.browser_download_url
    if ($LASTEXITCODE -ne 0) { Fail "下载 $($apkAsset.name) 失败" }
}
curl.exe -sS -x $Proxy -L -o $shaPath $shaAsset.browser_download_url
if ($LASTEXITCODE -ne 0) { Fail "下载 $($shaAsset.name) 失败" }

$localHash = (Get-FileHash $apkPath -Algorithm SHA256).Hash.ToLower()
$wantHash = (Get-Content $shaPath -Raw).Trim().ToLower()
if ($localHash -ne $wantHash) { Fail "sha256 不一致: local=$localHash want=$wantHash" }
Write-Host "APK sha256 校验通过: $localHash"

# ---------- 5. Gitee：建/复用 Release + attach ----------
$grel = $null
try {
    $rels = Invoke-RestMethod -Uri "$gApi/releases?access_token=$gtToken&per_page=100"
    $grel = $rels | Where-Object { $_.tag_name -eq $tag } | Select-Object -First 1
} catch { Write-Host "WARN: 读取 Gitee releases 失败: $_" -ForegroundColor Yellow }

if (-not $grel) {
    $headSha = (git rev-parse HEAD).Trim()
    $form = @{
        access_token     = $gtToken
        tag_name         = $tag
        name             = "QPlay $ver"
        body             = $notes
        prerelease       = "false"
        target_commitish = $headSha
    }
    try {
        $grel = Invoke-RestMethod -Method Post -Uri "$gApi/releases" -ContentType "application/x-www-form-urlencoded" -Body $form
        Write-Host "Gitee Release 已创建 id=$($grel.id)"
    } catch { Fail "创建 Gitee Release 失败: $_" }
} else {
    Write-Host "Gitee Release 已存在 id=$($grel.id)"
}
$rid = $grel.id
$existing = @()
if ($grel.assets) { $existing = @($grel.assets | ForEach-Object { $_.name }) }

foreach ($item in @(@{ p = $apkPath; n = $apkAsset.name }, @{ p = $shaPath; n = $shaAsset.name })) {
    if ($existing -contains $item.n) { Write-Host "Gitee 附件已存在，跳过: $($item.n)"; continue }
    $abs = (Resolve-Path $item.p).Path.Replace('\', '/')
    $out = curl.exe -sS -X POST "$gApi/releases/$rid/attach_files" -F "access_token=$gtToken" -F "file=@$abs"
    if ($out -match '"id"') { Write-Host "Gitee 已挂附件: $($item.n)" }
    else { Fail "Gitee 挂附件 $($item.n) 失败: $out" }
}

# ---------- 6. 收尾 ----------
Copy-Item $apkPath "QPlay-$ver.apk" -Force
Write-Host ""
Write-Host "== 发版完成 ==" -ForegroundColor Green
Write-Host "GitHub: https://github.com/deku772/QPlay/releases/tag/$tag"
Write-Host "Gitee : https://gitee.com/deku772/QPlay/releases/tag/$tag"
Write-Host "本地  : $((Join-Path $repo "QPlay-$ver.apk"))"
Write-Host "sha256: $localHash"