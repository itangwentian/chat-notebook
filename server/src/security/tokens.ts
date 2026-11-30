import crypto from 'node:crypto';

export function randomToken(bytes = 32): string {
  return crypto.randomBytes(bytes).toString('base64url');
}

export function sha256Hex(value: string | Buffer): string {
  return crypto.createHash('sha256').update(value).digest('hex');
}

export function hashToken(token: string): string {
  return sha256Hex(token);
}

export const ACCOUNT_ID_PATTERN = /^[a-f0-9]{64}$/;

export function isValidAccountId(accountId: string): boolean {
  return ACCOUNT_ID_PATTERN.test(accountId);
}

export function maskAccountId(accountId: string): string {
  if (accountId.length <= 16) {
    return '…';
  }
  return `${accountId.slice(0, 8)}…${accountId.slice(-8)}`;
}

export interface P256PublicKey {
  der: Buffer;
  key: crypto.KeyObject;
}

/**
 * 解析客户端提交的 SPKI DER（Base64URL）公钥，并确认它是 P-256（secp256r1）曲线。
 */
export function parseP256PublicKey(encoded: string): P256PublicKey {
  if (!/^[A-Za-z0-9_-]+$/.test(encoded)) {
    throw new Error('public key is not base64url');
  }
  const der = Buffer.from(encoded, 'base64url');
  const key = crypto.createPublicKey({ key: der, format: 'der', type: 'spki' });
  if (key.asymmetricKeyType !== 'ec') {
    throw new Error('public key is not EC');
  }
  if (key.asymmetricKeyDetails?.namedCurve !== 'prime256v1') {
    throw new Error('public key is not P-256');
  }
  return { der, key };
}

/**
 * 用 P-256 公钥验证 SHA-256 + DER 编码的 ECDSA 签名。任何异常都视为验签失败。
 */
export function verifyP256Signature(
  publicKey: crypto.KeyObject,
  message: string,
  signature: string,
): boolean {
  if (!/^[A-Za-z0-9_-]+$/.test(signature)) {
    return false;
  }
  const signatureBytes = Buffer.from(signature, 'base64url');
  if (signatureBytes.length === 0) {
    return false;
  }
  try {
    return crypto.verify(
      'sha256',
      Buffer.from(message, 'utf8'),
      { key: publicKey, dsaEncoding: 'der' },
      signatureBytes,
    );
  } catch {
    return false;
  }
}

export function buildAuthMessage(challengeId: string, nonce: string): string {
  return `chat-notebook-auth-v1:${challengeId}:${nonce}`;
}

export function buildRefreshMessage(refreshToken: string): string {
  return `chat-notebook-refresh-v1:${refreshToken}`;
}

export function buildDeleteAccountMessage(challengeId: string, nonce: string): string {
  return `chat-notebook-delete-account-v1:${challengeId}:${nonce}`;
}