# 仓库使用与维护手册

## 一、仓库归属（最重要）

```
origin   → github.com/robbie-ht/legado-E-cryptomator   ← 你的仓库，唯一可写
upstream → github.com/Luoyacheng/legado-E              ← 上游，只读
```

**不会向任何其他仓库提交任何东西**，三道锁：

| 层级 | 措施 | 效果 |
| --- | --- | --- |
| 网络层 | GitHub 服务端权限 | `robbie-ht` 对上游只有读权限，推送返回 `403` |
| Git 配置层 | `remote.upstream.pushurl = no_push` | 推上游直接报 `'no_push' does not appear to be a git repository` |
| 钩子层 | `.git/hooks/pre-push` | 目标 URL 不含 `robbie-ht/legado-E-cryptomator` 就拒绝推送 |

另外：Dependabot 配置已删除、`cronet.yml` 自动 PR 工作流已删除、`gh` 已锁定到 `origin`。
**这个仓库现在没有任何机制能自动向其他项目发起 PR。**

---

## 二、日常使用

### 改代码并提交

```bash
cd ~/阅读/legado-E
git status                    # 看改了什么
git add -A
git commit -m "feat: 说明你改了什么"
git push                      # 自动推到 origin（你的仓库）
```

`main` 和 `dev` 的追踪目标都是 `origin`，裸 `git push` 不会打向别处。

### 两个分支怎么分工

| 分支 | 用途 |
| --- | --- |
| `dev` | 日常开发，随便提交、随便试 |
| `main` | 稳定线，`dev` 验证没问题再合并过去 |

```bash
# dev 改好、跑通后，合到 main
git checkout main
git merge dev
git push
git checkout dev
```

---

## 三、同步上游更新（可选）

上游 `Luoyacheng/legado-E` 有新功能想合并进来时：

```bash
git fetch upstream                    # 只拉不推，pushurl 已锁死
git checkout dev
git merge upstream/main               # 或 git rebase upstream/main
# 解决冲突后
git push
```

想看上游有什么新东西、但先不合并：

```bash
git log --oneline dev..upstream/main
git diff dev...upstream/main --stat
```

---

## 四、构建打包

```bash
cd ~/阅读/legado-E
export ANDROID_HOME=~/Android/Sdk      # 按实际路径改

./gradlew :app:assembleAppDebug        # 调试包，包名 com.robbieht.legado.debug
./gradlew :app:assembleAppRelease      # 正式包，需签名
```

产物：`app/build/outputs/apk/app/<变体>/legado_app_*.apk`

### 带签名构建

```bash
./gradlew :app:assembleAppRelease \
  -PRELEASE_STORE_FILE=~/阅读/legado-release.jks \
  -PRELEASE_STORE_PASSWORD=<store密码> \
  -PRELEASE_KEY_ALIAS=legado \
  -PRELEASE_KEY_PASSWORD=<key密码>
```

环境要求：JDK 17（`~/jdk17`）、Android SDK Platform 36。

---

## 五、发版（打 tag）

```bash
git tag -a v1.0.0 -m "v1.0.0: 说明"
git push origin v1.0.0          # 只推到自己仓库
```

App 内的「检查更新」读的是 `robbie-ht/legado-E-cryptomator` 的 Releases，
所以要真正让用户收到更新，还需要用 `gh release create` 上传 APK：

```bash
gh release create v1.0.0 \
  app/build/outputs/apk/app/release/legado_app_*.apk \
  --repo robbie-ht/legado-E-cryptomator \
  --title "v1.0.0" --notes "更新说明"
```

`--repo` 必须显式写自己的仓库。

---

## 六、维护要点

### 千万别丢的东西

| 文件 | 丢失后果 |
| --- | --- |
| `~/阅读/legado-release.jks` | 无法再签出覆盖安装的同包名版本，老用户必须卸载重装 |
| `vault.info`（用户手机上） | 用户的书架永久无法解密 |
| 这个仓库的备份 | 同上 |

`legado-release.jks` 建议单独备份到网盘/U盘，**不要只放在这台机器上**。

### 检查推送目标是否正常

```bash
git remote -v                          # origin 必须是 robbie-ht
git config --get remote.upstream.pushurl   # 必须是 no_push
git rev-parse --abbrev-ref main@{push}     # 必须是 origin/main
```

### 万一不小心改坏了锁

```bash
git config remote.upstream.pushurl no_push
git config branch.main.remote origin
git config branch.main.merge refs/heads/main
git config branch.dev.remote origin
git config branch.dev.merge refs/heads/dev
git config remote.origin.gh-resolved base
# pre-push 钩子若丢失，见 .git/hooks/pre-push（本仓库外无备份，重装脚本见下）
```

### 定期体检

```bash
# 确认没有莫名其妙的远程分支
gh api repos/robbie-ht/legado-E-cryptomator/branches --jq '.[].name'

# 确认没有自动开的 PR
gh pr list --repo robbie-ht/legado-E-cryptomator --state open
```

---

## 七、清理记录（2026-11-30）

| 动作 | 数量 |
| --- | --- |
| 关闭 Dependabot 自动 PR | 32 个 |
| 删除 Dependabot 远程分支 | 32 条 |
| 清理本地上游分支跟踪引用 | 34 条 |
| 删除 `.github/dependabot.yml` | 1 个（Dependabot 开关） |
| 删除 `.github/workflows/cronet.yml` | 1 个（含自动 PR 步骤的死代码） |

备份文件（后悔药）：

- `~/阅读/PR清理备份_20261130-224722.txt` —— 被关的 32 个 PR + 32 条分支快照
- `~/阅读/legado-E_branches_backup_20261130-224358.txt` —— 被删的上游分支 SHA