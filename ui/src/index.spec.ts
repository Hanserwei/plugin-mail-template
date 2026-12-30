import { getComponentsLocale, setComponentsLocale } from '@halo-dev/components';
import tokenCatalog from '@halo-dev/design-tokens/tokens.json';
import { afterEach, expect, it } from 'vitest';
import { createSSRApp } from 'vue';
import { renderToString } from 'vue/server-renderer';
import plugin from './index';
import MailTemplates from './MailTemplates.vue';
import viewSource from './MailTemplates.vue?raw';
import { messagesFor } from './messages';

const originalLocale = getComponentsLocale();
afterEach(() => setComponentsLocale(originalLocale));

it('keeps the Tools route behind the original view permission', () => {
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

it.each([
  ['zh-CN', '邮件模板管理'],
  ['zh-TW', '郵件範本管理'],
  ['en', 'Mail templates'],
  ['es', 'Plantillas de correo'],
])('renders the read-only shell in %s without action controls', async (locale, title) => {
  setComponentsLocale(locale);
  const html = await renderToString(createSSRApp(MailTemplates));
  expect(html).toContain(title);
  expect(html).not.toMatch(/<(button|input|textarea|form)\b|draggable="true"/i);
});

it('falls back to English for an unknown console locale', () => {
  expect(messagesFor('fr')).toEqual(messagesFor('en'));
});

it('uses Halo theme colors that have light and dark appearances', () => {
  const colors = tokenCatalog.tokens
    .filter(({ mode, type }) => mode === 'appearance' && type === 'color')
    .map(({ token }) => token);
  const used = [...viewSource.matchAll(/var\((--ui-color-[\w-]+)\)/g)];
  expect(used.length).toBeGreaterThan(0);
  for (const [, token] of used) {
    expect(colors).toContain(token);
  }
});
