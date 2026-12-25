#!/usr/bin/env bash
# 将本地 release keystore 与口令上传为 GitHub Actions Secrets（供 .github/workflows/release.yml 使用）。
#
# 用法：
#   scripts/upload_release_secrets.sh [owner/repo]
#
# 未指定仓库时读取当前 git remote 对应仓库（需要已执行 `git remote add origin ...` 且 `gh auth login`）。
# 依赖：gh CLI、base64、keystore.properties 与其中登记的 keystore 文件。

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PROPS="$ROOT/keystore.properties"

if [ ! -f "$PROPS" ]; then
    echo "error: 未找到 $PROPS（本地签名配置，已 gitignore）" >&2
    exit 1
fi

# shellcheck disable=SC1090
source "$PROPS"

REPO="${1:-$(gh repo view --json nameWithOwner -q .nameWithOwner)}"
STORE_PATH="$ROOT/$storeFile"
if [ ! -f "$STORE_PATH" ]; then
    echo "error: 未找到 keystore 文件: $STORE_PATH" >&2
    exit 1
fi

if [ -z "${storePassword:-}" ] || [ -z "${keyAlias:-}" ] || [ -z "${keyPassword:-}" ]; then
    echo "error: keystore.properties 缺少 storePassword / keyAlias / keyPassword" >&2
    exit 1
fi

echo "上传 Secrets 到 $REPO ..."
printf '%s' "$(base64 < "$STORE_PATH" | tr -d '\n')" | gh secret set KEYSTORE_BASE64 --repo "$REPO"
printf '%s' "$storePassword" | gh secret set KEYSTORE_PASSWORD --repo "$REPO"
printf '%s' "$keyAlias" | gh secret set KEY_ALIAS --repo "$REPO"
printf '%s' "$keyPassword" | gh secret set KEY_PASSWORD --repo "$REPO"
echo "完成：KEYSTORE_BASE64 / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD 已写入 $REPO"
