import { loadConfig } from './config';
import { migrate, openDatabase } from './db';
import { buildApp } from './app';
import { diskFreeBytes } from './disk';
import { SyncService } from './sync';

async function main(): Promise<void> {
  const config = loadConfig();
  const db = openDatabase(config.dataDir);
  migrate(db);

  const app = buildApp({
    config,
    db,
    diskFreeBytes,
    logger: {
      level: config.env === 'test' ? 'silent' : 'info',
      redact: {
        paths: [
          'req.headers.authorization',
          'req.headers.cookie',
          'req.headers["x-captcha-token"]',
          'req.headers["x-challenge-id"]',
          'req.headers["x-challenge-signature"]',
          'req.headers["x-sync-author"]',
          'req.headers["x-sync-digest"]',
          'res.headers["set-cookie"]',
        ],
        censor: '[redacted]',
      },
      base: undefined,
      timestamp: true,
    },
  });

  const sync = new SyncService({ db, config, diskFreeBytes });
  const gcTimer = setInterval(() => {
    try {
      const removed = sync.gcTombstones();
      if (removed > 0) app.log.info({ removed }, 'expired tombstones removed');
    } catch (error) {
      app.log.error({ err: { name: (error as Error).name } }, 'tombstone cleanup failed');
    }
  }, 3_600_000);
  gcTimer.unref();

  const shutdown = async (signal: string) => {
    app.log.info({ signal }, 'shutting down');
    clearInterval(gcTimer);
    await app.close();
    db.close();
    process.exit(0);
  };
  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('SIGTERM', () => void shutdown('SIGTERM'));

  await app.listen({ host: config.host, port: config.port });
  app.log.info(
    { env: config.env, dataDir: config.dataDir, freeBytes: diskFreeBytes(config.dataDir) },
    'chat-notebook-server started',
  );
}

main().catch((error) => {
  console.error('启动失败:', (error as Error).message);
  process.exit(1);
});