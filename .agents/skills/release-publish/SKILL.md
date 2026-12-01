---
name: release-publish
description: Publish release APK to GitHub and Gitee over SSH. Use when the user asks to 发布 Release、发版、publish release, upload APK, or ship a new version. Do not use for debug builds.
---

# Release 发布（GitHub + Gitee）

一次发版同时覆盖两个远端：源码只在 GitHub，Gitee 仓库只承载 Release 产物。

## 事实与约束

- GitHub 远端 `origin` = `git@github.com:itangwentian/chat-notebook.git`（SSH）
- Gitee 远端 `gitee` = `git@gitee.com:vetang/chat_notebook_release_apk.git`（SSH，公开仓库，禁止推送源码与历史）
- 版本号来源 `app/build.gradle.kts` 的 `versionName` / `versionCode`，tag 固定为 `v<versionName>`
- SSH 只能推送 git 引用。两端的 Release 页面与附件都只能走 HTTPS：
  - GitHub REST API 使用 git credential manager 中已存的令牌（已验证可调用）
  - Gitee OpenAPI 需要私人令牌（当前未配置），因此默认把 APK 作为 `releases/<tag>` 分支文件发布，得到公开下载直链
- APK 不提交到 GitHub 仓库；Gitee 侧只出现在 `releases/<tag>` 分支

## 步骤

### 1. 预检

```powershell
git status --short                      # 必须为空
git rev-parse --abbrev-ref HEAD         # 预期 main
git fetch origin --tags
git log --oneline -5
Select-String -Path app\build.gradle.kts -Pattern 'versionCode|versionName'
```

确定 `$ver` 与 `$tag = "v$ver"`，并确认 tag 未发布过：

```powershell
git ls-remote --tags origin $tag
git ls-remote --tags gitee $tag
```

任一端已存在同 tag 时停止，向用户确认是新版本号还是重复发版。

### 2. 构建

```powershell
.\gradlew.bat assembleRelease
Get-Item app\build\outputs\apk\release\app-release.apk | Select-Object Length, LastWriteTime
```

产物路径固定为 `app\build\outputs\apk\release\app-release.apk`。构建失败或产物缺失时不要继续发布。

### 3. GitHub：tag + Release + 附件

```powershell
git tag $tag
git push origin $tag
```

用凭据管理器里的令牌调用 REST API：

```powershell
$q = "protocol=https`nhost=github.com`n`n"
$cred = @{}
($q | git credential fill) | ForEach-Object { if ($_ -match '^([^=]+)=(.*)$') { $cred[$matches[1]] = $matches[2] } }
$hdr = @{ Authorization = "Bearer $($cred['password'])"; 'User-Agent' = 'chat-notebook-release'; Accept = 'application/vnd.github+json' }
$repoPath = 'itangwentian/chat-notebook'
$notes = (git log --oneline --no-decorate "$tag^..$tag" | Out-String)
$body = @{ tag_name = $tag; name = $tag; body = $notes; draft = $false; prerelease = $false } | ConvertTo-Json
$rel = Invoke-RestMethod -Method Post -Uri "https://api.github.com/repos/$repoPath/releases" -Headers $hdr -Body $body -ContentType 'application/json'
$apk = 'app\build\outputs\apk\release\app-release.apk'
Invoke-RestMethod -Method Post -Uri "https://uploads.github.com/repos/$repoPath/releases/$($rel.id)/assets?name=chat_notebook-$ver.apk" -Headers $hdr -InFile $apk -ContentType 'application/vnd.android.package-archive'
```

发布说明用本版本提交摘要，或用户提供的文案。GitHub Release 创建失败（如 422 already_exists）时不要重试创建，改为查询已有 Release 并补传附件。

### 4. Gitee：空提交 + tag + 仅含 APK 的分支

```powershell
git remote get-url gitee 2>$null
# 不存在时：git remote add gitee git@gitee.com:vetang/chat_notebook_release_apk.git

$base = (git ls-remote gitee refs/heads/master).Split("`t")[0]
$tree = (cmd /c "git mktree < NUL")                       # 空树，不含任何文件
$empty = (git commit-tree $tree -p $base -m "chore: $tag 发布占位")

$env:GIT_INDEX_FILE = "$env:TEMP\gitee-rel-index"
if (Test-Path $env:GIT_INDEX_FILE) { Remove-Item $env:GIT_INDEX_FILE -Force }
git read-tree --empty
$blob = (git hash-object -w app\build\outputs\apk\release\app-release.apk)
git update-index --add --cacheinfo "100644,$blob,chat_notebook-$ver.apk"
$apkTree = (git write-tree)
Remove-Item Env:\GIT_INDEX_FILE
$apkCommit = (git commit-tree $apkTree -p $empty -m "release(apk): $tag")

git push gitee "${empty}:refs/heads/master" "${empty}:refs/tags/$tag" "${apkCommit}:refs/heads/releases/$tag"
```

注意：PowerShell 里 `"" | git mktree` 会因换行报 input format error，必须用 `cmd /c "git mktree < NUL"`。

若之后配置了 Gitee 私人令牌，可改用发行版 API 创建正式 Release 并上传附件：
`POST https://gitee.com/api/v5/repos/vetang/chat_notebook_release_apk/releases`（`tag_name`/`name`/`body`），再 `POST .../releases/{id}/attach_files` 上传 APK。

### 5. 校验

```powershell
$hdrGh = @{ Authorization = "Bearer $($cred['password'])"; 'User-Agent' = 'chat-notebook-release' }
$r = Invoke-RestMethod -Uri "https://api.github.com/repos/$repoPath/releases/tags/$tag" -Headers $hdrGh
$r.assets | Select-Object name, size, browser_download_url

$raw = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/$tag/chat_notebook-$ver.apk"
(Invoke-WebRequest -Uri $raw -Headers @{ Range = 'bytes=0-0' } -TimeoutSec 30).Headers['Content-Range']
```

两端产物字节数与本地 APK 一致才算成功。GitHub 附件大小应等于本地文件大小；Gitee 的 `Content-Range` 尾部总长应等于本地文件大小。

### 6. 输出

报告版本号、versionCode、两端下载链接、APK 大小，以及未完成的验证（如真机安装、签名校验）。

## 失败处理

- GitHub 401：令牌失效，让用户重新登录 git credential manager 后重试。
- GitHub 422：tag 已有 Release，不要重复创建。
- Gitee tag 冲突：每个版本使用新的空提交，tag 不复用。
- 一端成功一端失败：不回滚已完成的一端，报告各自状态与重试命令。
- release APK 为 unsigned（产物名含 unsigned）时停止发布，先补签名配置。

## 不要做

- 不要向 Gitee 推送源码、分支历史或除 APK 之外的文件
- 不要向 GitHub 提交 APK 等构建产物
- 不要在未验证两边产物大小一致的情况下宣布发布完成