---
name: release-publish
description: Publish a release end to end — bump version, build APK, ship to GitHub and Gitee, sync the official download page, and push the changes. Use when the user asks to 发版、发布 Release、更新官网下载地址, ship a new version, or upload APK. Do not use for debug builds.
---

# Release 发布全流程（版本 → 构建 → 双端发布 → 官网 → 推送）

一次执行覆盖：版本号与 README、Release APK、GitHub/Gitee 产物、官网下载区与部署、git 提交推送。

## 事实与约束

- 仓库为单仓库，根目录即 Android 工程；官网静态源文件在 `docs/site/`
- GitHub 远端 `origin` = `git@github.com:itangwentian/chat-notebook.git`（SSH）
- Gitee 远端 `gitee` = `git@gitee.com:vetang/chat_notebook_release_apk.git`（SSH，公开仓库，禁止推送源码与历史）
- 版本号来源 `app/build.gradle.kts` 的 `versionName` / `versionCode`，tag 固定为 `v<versionName>`
- 官网托管站点 ID `37nn04uxqae1lhiefyj`，线上地址 `https://37nn04uxqae1lhiefyj.traesite.cn`
- SSH 只能推送 git 引用。两端的 Release 页面与附件只能走 HTTPS：
  - GitHub REST API 使用 git credential manager 中已存的令牌
  - Gitee OpenAPI 需要私人令牌（当前未配置），因此把 APK 作为 `releases/<tag>` 分支文件发布，得到公开下载直链
- APK 不提交到 GitHub 仓库；Gitee 侧只出现在 `releases/<tag>` 分支
- Gitee 直链下载上限 10 MiB，包体超限需先裁剪资源再发版

## 步骤

### 1. 预检与版本号

```powershell
git status --short                      # 先处理或确认已知改动，再进入发版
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

版本号递增规则：`versionName` 末位 +1，`versionCode` +1（如 1.5.8/64 → 1.5.9/65）。

### 2. 同步版本与说明

依次更新：

- `app/build.gradle.kts`：`versionCode` / `versionName`
- `README.md`：开头的「最新版本 vX」链接文字、技术栈章节的「当前版本 X（versionCode N）」、更新记录最上方新增 `rN · 日期：本次改动摘要，发布 X`
- `docs/site/index.html`：下载链接里的版本号、`versionCode N`、更新日期、APK 大小，必要时补本次功能说明与常见问题

检查残留旧版本号：

```powershell
Select-String -Path README.md,docs\site\index.html -Pattern '1\.4\.|versionCode 6[0-3]'
```

### 3. 构建

```powershell
.\gradlew.bat assembleRelease
Get-Item app\build\outputs\apk\release\app-release.apk | Select-Object Length, LastWriteTime
```

产物路径固定为 `app\build\outputs\apk\release\app-release.apk`。构建失败、产物缺失或文件名含 unsigned 时不要继续。记录字节数，供后续校验与官网文案使用。

### 4. 提交并推送源码

```powershell
git add app/build.gradle.kts README.md docs/site/index.html
git commit -m "chore: 发布 $ver，<一句话变更>"
git push origin main
git tag $tag
git push origin $tag
```

未参与本次发版的无关改动不要带进来，单独报告留在工作区。

### 5. GitHub：Release + 附件

用凭据管理器里的令牌调用 REST API：

```powershell
$q = "protocol=https`nhost=github.com`n`n"
$cred = @{}
($q | git credential fill) | ForEach-Object { if ($_ -match '^([^=]+)=(.*)$') { $cred[$matches[1]] = $matches[2] } }
$hdr = @{ Authorization = "Bearer $($cred['password'])"; 'User-Agent' = 'chat-notebook-release'; Accept = 'application/vnd.github+json' }
$repoPath = 'itangwentian/chat-notebook'
$body = @{ tag_name = $tag; name = $tag; body = '<本版说明>'; draft = $false; prerelease = $false } | ConvertTo-Json
$rel = Invoke-RestMethod -Method Post -Uri "https://api.github.com/repos/$repoPath/releases" -Headers $hdr -Body $body -ContentType 'application/json'
"release id: $($rel.id)"
```

上传附件优先用仓库内脚本（curl / Invoke-RestMethod 在本机会出现 `Recv failure`、`SEC_E_MESSAGE_ALTERED`，不要反复重试同一命令）：

```powershell
$uploadUrl = "https://uploads.github.com/repos/$repoPath/releases/$($rel.id)/assets?name=chat_notebook-$ver.apk"
node .agents\skills\release-publish\scripts\upload-github-asset.mjs $uploadUrl "app\build\outputs\apk\release\app-release.apk" $cred['password']
```

Release 创建失败（422 already_exists）时不要重复创建，改为查询已有 Release 并用同样方式补传附件。

### 6. Gitee：空提交 + tag + 仅含 APK 的分支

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

### 7. 校验双端产物

```powershell
$r = Invoke-RestMethod -Uri "https://api.github.com/repos/$repoPath/releases/tags/$tag" -Headers $hdr
$r.assets | Select-Object name, size, state

$raw = "https://gitee.com/vetang/chat_notebook_release_apk/raw/releases/$tag/chat_notebook-$ver.apk"
(Invoke-WebRequest -Uri $raw -Headers @{ Range = 'bytes=0-0' } -TimeoutSec 30).Headers['Content-Range']
```

GitHub 附件 `size` 与 Gitee `Content-Range` 尾部总长都必须等于本地 APK 字节数，否则不宣布发布完成。

### 8. 官网下载区同步与部署

站点源文件已在仓库 `docs/site/`，直接改其版本号与文案（步骤 2 已完成）。部署用 deployment 插件的 CLI：

```powershell
# 定位最新的 trae-deploy.exe（插件版本号会变）
$exe = Get-ChildItem "$env:USERPROFILE\.trae-cn\plugins\trae-remote-official\deployment" -Recurse -Filter trae-deploy.exe |
  Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName

# 暂存：CLI 要求文件位于 <source-dir>\public
$sourceDir = Join-Path ([System.IO.Path]::GetTempPath()) ("trae-deploy-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path (Join-Path $sourceDir "public") -Force | Out-Null
Copy-Item "docs\site\index.html" (Join-Path $sourceDir "public")
Copy-Item "docs\site\images" (Join-Path $sourceDir "public\images") -Recurse
'{}' | Set-Content (Join-Path $sourceDir "exec.json") -Encoding utf8NoBOM

$cmdLine = '"' + $exe + '" deployments create --site-id 37nn04uxqae1lhiefyj --title "下载更新至 v' + $ver + '" --description "<本版说明>" --type static-web --source-dir "' + $sourceDir + '" --execution-config "' + $sourceDir + '\exec.json" --app-tags 123,289'
& cmd.exe /d /s /c $cmdLine
```

从输出取 `deploymentId`，等待完成并核验线上内容：

```powershell
& cmd.exe /d /s /c "`"$exe`" deployments wait --deployment-id <deploymentId> --timeout-seconds 180"
$c = (Invoke-WebRequest -Uri 'https://37nn04uxqae1lhiefyj.traesite.cn' -TimeoutSec 30 -UseBasicParsing).Content
($c | Select-String -Pattern "v$ver|versionCode <code>|chat_notebook-$ver\.apk" -AllMatches).Matches.Value | Group-Object | Select-Object Name,Count
Get-ChildItem ([System.IO.Path]::GetTempPath()) -Directory -Filter "trae-deploy-*" | Remove-Item -Recurse -Force
```

### 9. 提交推送剩余改动并输出

```powershell
git add docs/site/index.html
git commit -m "docs(site): 下载更新至 $ver"
git push origin main
git status --short
```

报告：版本号、versionCode、两端下载链接、APK 字节数、官网部署 ID、提交号，以及未完成的验证（如真机安装、签名校验）。

## 失败处理

- GitHub 401：令牌失效，让用户重新登录 git credential manager 后重试。
- GitHub 上传连接被重置或 `SEC_E_MESSAGE_ALTERED`：改用 `scripts/upload-github-asset.mjs` 直传，不要反复重试 curl。
- GitHub 422：tag 已有 Release，不要重复创建。
- Gitee 直链超 10 MiB：裁剪无用语言资源后重新构建。
- Gitee tag 冲突：每个版本使用新的空提交，tag 不复用。
- 官网部署失败：保留已完成的 Release，报告部署错误与线上仍是旧版的事实。
- 一端成功一端失败：不回滚已完成的一端，报告各自状态与重试命令。

## 不要做

- 不要向 Gitee 推送源码、分支历史或除 APK 之外的文件
- 不要向 GitHub 提交 APK 等构建产物
- 不要在未验证两端产物大小一致、官网线上版本正确前宣布发布完成
- 不要跳过源码与官网改动的提交推送