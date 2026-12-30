import tokenCatalog from '@halo-dev/design-tokens/tokens.json';
import { expect, it } from 'vitest';
import plugin from './index';
import { messagesFor } from './messages';

it('keeps the original Tools route behind view permission', () => {
  expect(plugin.routes).toMatchObject([
    {
      parentName: 'ToolsRoot',
      route: {
        path: '/mail-template',
        name: 'MailTemplate',
        meta: { permissions: ['plugin:mail-template:view'] },
      },
    },
  ]);
});

it('selects console messages independently of template language', () => {
  expect(messagesFor('zh-CN').title).toBe('邮件模板管理');
  expect(messagesFor('en').title).toBe('Mail templates');
  expect(messagesFor('zh-TW').title).toBe('郵件範本管理');
  expect(messagesFor('es').title).toBe('Plantillas de correo');
  expect(messagesFor('fr')).toEqual(messagesFor('en'));
  expect(Object.keys(messagesFor('en')).sort()).toEqual(Object.keys(messagesFor('zh-CN')).sort());
});

it('uses appearance tokens and their Halo-derived states in the whole workbench', () => {
  const sources = import.meta.glob(['./**/*.vue', './*.css'], {
    query: '?raw',
    import: 'default',
    eager: true,
  });
  const colors = tokenCatalog.tokens
    .filter((t) => t.mode === 'appearance' && t.type === 'color')
    .map((t) => t.token);
  const code = Object.values(sources).join('\n');
  const used = [...code.matchAll(/var\((--ui-color-[\w-]+)\)/g)];
  expect(used.length).toBeGreaterThan(20);
  for (const [, token] of used) {
    if (colors.includes(token!)) continue;
    if (token === '--ui-color-surface-hover' || token === '--ui-color-surface-selected') continue;
    expect(colors).toContain(token!.replace(/-(strong|soft)$/, ''));
  }
  expect(code).not.toMatch(/#[0-9a-f]{6}\b|v-html\b|useRouteQuery\b|yunext\.cn/i);
});
