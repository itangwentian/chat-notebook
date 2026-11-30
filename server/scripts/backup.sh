#!/usr/bin/env bash
# Chat Notebook 云同步服务端备份脚本
# 依赖: sqlite3（Debian/Ubuntu: apt install sqlite3）
# 用法: ./scripts/backup.sh [数据目录] [备份目录] [保留天数]
# 默认: /var/lib/chat-notebook  /var/backups/chat-notebook  14
set -euo pipefail

DATA_DIR="${1:-/var/lib/chat-notebook}"
BACKUP_DIR="${2:-/var/backups/chat-notebook}"
RETENTION_DAYS="${3:-14}"
DB_FILE="${DATA_DIR}/chat-notebook.sqlite"

if [ ! -f "${DB_FILE}" ]; then
  echo "找不到数据库: ${DB_FILE}" >&2
  exit 1
fi

if ! command -v sqlite3 >/dev/null 2>&1; then
  echo "缺少 sqlite3 命令，请先安装" >&2
  exit 1
fi

mkdir -p "${BACKUP_DIR}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
TARGET="${BACKUP_DIR}/chat-notebook-${STAMP}.sqlite"

# WAL 模式下用 sqlite3 的在线备份，避免直接拷贝产生不一致快照
sqlite3 "${DB_FILE}" ".timeout 5000" ".backup '${TARGET}'"

# 简单完整性校验
if ! sqlite3 "${TARGET}" "PRAGMA integrity_check;" | grep -q '^ok$'; then
  echo "备份完整性校验失败: ${TARGET}" >&2
  rm -f "${TARGET}"
  exit 1
fi

gzip -f "${TARGET}"
echo "备份完成: ${TARGET}.gz"

# 清理过期备份
find "${BACKUP_DIR}" -name 'chat-notebook-*.sqlite.gz' -type f -mtime "+${RETENTION_DAYS}" -delete
echo "已清理 ${RETENTION_DAYS} 天前的备份"