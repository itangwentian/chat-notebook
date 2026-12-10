import { describe, expect, it } from 'vitest';
import { intlLocale, parseLanguage, translate } from '../src/i18n';

describe('服务端多语言', () => {
  it('按 q 权重与顺序选择支持的语言', () => {
    expect(parseLanguage(undefined)).toBe('zh');
    expect(parseLanguage('   ')).toBe('zh');
    expect(parseLanguage('zh-CN,zh;q=0.9,en;q=0.8')).toBe('zh');
    expect(parseLanguage('ja-JP,en;q=0.5')).toBe('ja');
    expect(parseLanguage('en-US,en;q=0.9')).toBe('en');
    expect(parseLanguage('fr-FR,de;q=0.9')).toBe('en');
    expect(parseLanguage('*')).toBe('zh');
    expect(parseLanguage('fr-FR;q=0.1,ja;q=0.9')).toBe('ja');
  });

  it('三语消息与占位符', () => {
    expect(translate('zh', 'unauthorized')).toBe('缺少访问令牌');
    expect(translate('en', 'unauthorized')).toBe('Missing access token');
    expect(translate('ja', 'unauthorized')).toBe('アクセストークンがありません');

    expect(translate('zh', 'batch_read_limit', { limit: 20 })).toBe('单次最多读取 20 个会话');
    expect(translate('en', 'batch_read_limit', { limit: 20 })).toBe('At most 20 conversations can be read at once');
    expect(translate('ja', 'batch_read_limit', { limit: 20 })).toBe('一度に読み取れる会話は最大 20 件です');
  });

  it('字段名参数按同一语言翻译', () => {
    expect(translate('en', 'field_invalid', { field: 'label.title' })).toBe('Invalid title');
    expect(translate('ja', 'field_unknown', { field: 'label.messages' })).toBe(
      'メッセージ一覧 に未知のフィールドが含まれています',
    );
  });

  it('页面语言标签', () => {
    expect(intlLocale('zh')).toBe('zh-CN');
    expect(intlLocale('en')).toBe('en-US');
    expect(intlLocale('ja')).toBe('ja-JP');
  });
});
