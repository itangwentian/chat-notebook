import type { MessageKey, MessageParams } from './i18n';

/** API 错误：只携带消息键与参数，最终按请求语言渲染 message。 */
export class ApiError extends Error {
  readonly statusCode: number;
  readonly code: string;
  readonly messageKey: MessageKey;
  readonly params: MessageParams;
  readonly extra: Record<string, unknown>;

  constructor(
    statusCode: number,
    code: string,
    messageKey: MessageKey,
    params: MessageParams = {},
    extra: Record<string, unknown> = {},
  ) {
    super(messageKey);
    this.name = 'ApiError';
    this.statusCode = statusCode;
    this.code = code;
    this.messageKey = messageKey;
    this.params = params;
    this.extra = extra;
  }
}
