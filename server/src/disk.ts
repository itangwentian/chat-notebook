import fs from 'node:fs';

/** 返回数据目录所在文件系统的可用字节数；无法获取时返回 Infinity（不在测试/异常时阻断写入）。 */
export function diskFreeBytes(directory: string): number {
  if (directory === ':memory:') return Number.MAX_SAFE_INTEGER;
  try {
    const stats = fs.statfsSync(directory);
    return Number(stats.bavail) * Number(stats.bsize);
  } catch {
    return Number.MAX_SAFE_INTEGER;
  }
}