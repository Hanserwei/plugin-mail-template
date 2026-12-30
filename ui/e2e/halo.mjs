import assert from 'node:assert/strict';
import { randomBytes, randomUUID } from 'node:crypto';
import { mkdir, readFile } from 'node:fs/promises';
import { basename } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright';

const [port, smtp, inbox, oldJar, jar] = process.argv.slice(2);
const site = 'http://127.0.0.1:' + port;
const name = 'plugin-mail-template';
const version = basename(jar).slice(name.length + 1, -4);
const admin = 'mailadmin';
const password = randomBytes(18).toString('hex') + '!Az9';
const core = '/apis/api.console.halo.run/v1alpha1';
const plugins = core + '/plugins/';
const notifications = '/apis/notification.halo.run/v1alpha1/';
const api = '/apis/console.api.mail-template.halo.run/v1alpha1';
const templates = api + '/mailtemplates/';
const bundles = api + '/mailtemplatebundles';
const login = 'login-email-code';
const authReasons = [login, 'email-verification', 'sudo-email-code', 'reset-password-by-email'];
const recipient = 'test@example.invalid';
const screenshots = 'ui/build/acceptance';

async function request(method, path, body, status = 200, user = admin, headers = {}) {
  if (user) headers.Authorization = 'Basic ' + Buffer.from(user + ':' + password).toString('base64');
  if (body && !(body instanceof FormData || body instanceof URLSearchParams)) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(body);
  }
  const response = await fetch(site + path, {
    method, headers, body, redirect: 'manual', signal: AbortSignal.timeout(60_000),
  });
  const text = await response.text();
  assert.equal(response.status, status, method + ' ' + path + ' returned ' + response.status);
  return text && response.ok ? JSON.parse(text) : undefined;
}

const get = (path) => request('GET', path);
const post = (path, body, status) => request('POST', path, body, status);
const state = (enable) => request('PUT', plugins + name + '/plugin-state', { enable, async: false });
async function upload(path, file) {
  const form = new FormData();
  form.append('file', new Blob([await readFile(file)]), basename(file));
  await post(plugins + path, form);
}

async function resources(type) {
  const { items, total } = await get(notifications + type + '?size=100');
  assert.equal(items.length, total);
  return items.sort((a, b) => a.metadata.name.localeCompare(b.metadata.name));
}

async function upgrade() {
  await request('POST', '/system/setup', new URLSearchParams({
    username: admin, password, email: 'admin@example.invalid', siteTitle: '模板演示站',
    externalUrl: site + '/', language: 'zh-CN',
  }), 204, null);
  await upload('install', oldJar);
  await state(true);
  const legacy = [[login, 'default'], ['email-verification', 'zh_CN'],
    ['sudo-email-code', 'default'], ['new-device-login', 'en']];
  for (const [reason, language] of legacy) {
    const variable = reason === 'new-device-login' ? '${site.title}' : '${code}';
    // Include one legacy HTML expression outside the supported subset.
    const html = reason === login ? '[(' + variable + ')]' : '[[' + variable + ']]';
    await request('PUT', templates + reason, {
      language, title: '旧版 · ' + reason, htmlBody: '<p>旧版 ' + html + '</p>',
      rawBody: '旧版 [(' + variable + ')]',
    });
  }
  const before = await resources('notificationtemplates');
  const old = before.filter((row) => row.metadata.name.startsWith('template-one-'));
  assert.equal(old.length, legacy.length);
  await state(false);
  await upload(name + '/upgrade', jar);
  await state(true);
  assert.deepEqual(await resources('notificationtemplates'), before);
  const provider = (await get(core + '/ui-plugins/-/providers')).providers.find((p) => p.name === name);
  assert.equal(provider.kind, 'esm');
  assert.equal(provider.version, version);
  for (const path of [provider.entry, provider.style]) {
    assert.ok(path.startsWith('/plugins/' + name + '/assets/console/'));
    assert.equal((await fetch(site + path)).status, 200);
  }
  const backup = await get(bundles);
  for (const { spec, metadata } of old) {
    const { reasonType, language } = spec.reasonSelector;
    const detail = await get(templates + reasonType + '?language=' + language);
    assert.equal(detail.overrideState, 'legacy');
    assert.equal(detail.template.metadata.name, metadata.name);
    assert.deepEqual(detail.template.spec, spec);
    assert.ok(backup.items.some((item) => item.reasonTypeName === reasonType &&
      item.language === language && item.htmlBody === spec.template.htmlBody));
  }
  await post(templates + login + '/preview', {}, 422);
  const list = await get(api + '/mailtemplates?size=100');
  for (const { reasonType } of list.items) {
    const path = templates + reasonType.metadata.name;
    const { defaultTemplate } = await get(path + '?language=default');
    assert.ok((await post(path + '/preview', defaultTemplate)).renderedTitle);
  }
  assert.ok(list.items.length >= 8);
  assert.deepEqual(await resources('notificationtemplates'), before);
  console.log('Upgrade 1.1.5 → ' + version + ': 4 exact legacy records, ESM assets, core previews OK');
}

async function permissions() {
  const path = templates + 'reset-password-by-email';
  for (const role of ['none', 'view', 'manage', 'verify']) {
    const user = 'qa-' + role;
    await post(core + '/users', { name: user, displayName: user, email: user + '@example.invalid', password });
    const grants = role === 'none' ? [] : [...new Set(['view', role])];
    for (const grant of grants) {
      await post('/api/v1alpha1/rolebindings', {
        apiVersion: 'v1alpha1', kind: 'RoleBinding', metadata: { name: user + '-' + grant },
        subjects: [{ kind: 'User', name: user, apiGroup: '' }],
        roleRef: { kind: 'Role', name: 'mail-template-role-' + grant, apiGroup: '' },
      }, 201);
    }
    await request('GET', path, undefined, role === 'none' ? 403 : 200, user);
    await request('POST', path + '/preview', {}, role === 'manage' ? 200 : 403, user);
    // A valid verify-only caller reaches the disabled SMTP adapter.
    await request('POST', path + '/verify-send', { recipient }, role === 'verify' ? 503 : 403, user);
  }
  console.log('Halo permissions: no access / view / manage / verify and disabled SMTP OK');
}

async function prepareMail() {
  for (const reasonType of authReasons) {
    const subscriber = 'anonymousUser#' + recipient;
    await post(notifications + 'subscriptions', {
      apiVersion: 'notification.halo.run/v1alpha1', kind: 'Subscription',
      metadata: { name: 'qa-' + reasonType },
      spec: {
        subscriber: { name: subscriber }, unsubscribeToken: randomUUID(),
        reason: { reasonType, subject: { kind: 'User', apiVersion: 'User', name: subscriber } },
      },
    }, 201);
  }
  await post(core + '/notifiers/default-email-notifier/sender-config', {
    enable: true, host: '127.0.0.1', port: Number(smtp), username: 'sender@example.invalid',
    password: randomUUID(), encryption: 'NONE',
  });
}

async function snapshot() {
  return Promise.all(['subscriptions', 'reasons', 'notifications'].map(resources));
}

async function mailpit(path) {
  const response = await fetch('http://127.0.0.1:' + inbox + '/api/v1/' + path);
  assert.ok(response.ok);
  return response.json();
}

async function checkDelivery(number, reason) {
  const { total, messages } = await mailpit('messages');
  assert.equal(total, number);
  const mail = await mailpit('message/' + messages[0].ID);
  assert.deepEqual(mail.To.map((to) => to.Address), [recipient]);
  assert.equal(mail.Cc.length + mail.Bcc.length, 0);
  const title = reason === login ? '登录确认 · 模板演示站' : '草稿 · ' + reason;
  assert.equal(mail.Subject, '[模板测试] ' + title);
  const sample = reason === 'reset-password-by-email' ? 'https://example.invalid/reset' : 'DEMO-CODE';
  for (const body of [mail.HTML, mail.Text]) {
    assert.ok(body.includes('仅为样例') && body.includes(sample), reason);
  }
  console.log('Mailpit: ' + reason + ', one recipient, both MIME parts OK');
}

async function workbench(page) {
  const path = templates + login;
  const click = (id) => page.getByTestId(id).click();
  async function action(method, url, trigger, status = 200) {
    const [response] = await Promise.all([
      page.waitForResponse((r) => r.request().method() === method && new URL(r.url()).pathname === url),
      trigger(),
    ]);
    assert.equal(response.status(), status, method + ' ' + url);
    return response;
  }
  async function edit(text) {
    const editor = page.locator('.source .cm-content:visible');
    await editor.click();
    await editor.press('ControlOrMeta+a');
    await page.keyboard.insertText(text);
  }
  async function download() {
    const [file] = await Promise.all([page.waitForEvent('download'), click('export')]);
    assert.equal(file.suggestedFilename(), 'mail-templates.json');
    return JSON.parse(await readFile(await file.path(), 'utf8'));
  }

  await page.goto(site + '/console/mail-template');
  await page.locator('input[name=username]').fill(admin);
  const input = page.locator('input[type=password]');
  await input.fill(password);
  await input.press('Enter');
  await page.waitForURL(/\/console\//);
  if (!page.url().endsWith('/mail-template')) await page.goto(site + '/console/mail-template');
  await page.locator('[data-reason="' + login + '"]').click();
  await page.locator('.detail header code').filter({ hasText: login }).waitFor();
  const subject = page.locator('#mail-subject');
  assert.equal(await subject.inputValue(), '旧版 · ' + login);
  const before = await resources('notificationtemplates');
  const invalid = await action('POST', path + '/validate', () => click('validate'), 400);
  assert.equal((await invalid.json()).field, 'htmlBody');
  await subject.fill('登录确认 · [(${site.title})]');
  await edit('<h2>登录确认</h2>\n<p>您的示例验证码为 <b>[[${code}]]</b></p>');
  await click('rawBody');
  await edit('示例验证码为 [(${code})]');
  await click('htmlBody');
  assert.ok((await (await action('POST', path + '/validate', () => click('validate'))).json()).valid);
  const response = await action('POST', path + '/preview', () => click('preview'));
  const preview = await response.json();
  assert.equal(preview.renderedTitle, '登录确认 · 模板演示站');
  assert.equal(preview.renderedRawBody, '示例验证码为 DEMO-CODE');
  assert.ok(preview.renderedHtmlBody.includes('<b>DEMO-CODE</b>'));
  await page.frameLocator('.preview iframe').getByText('DEMO-CODE', { exact: true }).waitFor();
  assert.equal(await page.locator('.preview iframe').getAttribute('sandbox'), '');
  await page.screenshot({ path: screenshots + '/preview.png' });
  await click('diff');
  await page.locator('.diff .added pre').filter({ hasText: '登录确认' }).first().waitFor();
  assert.equal(await page.locator('.diff .removed pre').first().textContent(),
    (await get(path)).defaultTemplate.title);
  await page.screenshot({ path: screenshots + '/diff.png' });
  assert.deepEqual(await resources('notificationtemplates'), before);
  console.log('Console: edit, validation error and correction, server preview, sandbox and Diff OK');

  const saved = await action('PUT', path, () => click('save'));
  const content = await saved.json();
  assert.equal(content.template.metadata.name, 'template-one-' + login);
  assert.equal(content.template.spec.template.title, '登录确认 · [(${site.title})]');
  const stale = await saved.request().headerValue('if-match');
  assert.ok(stale && stale !== (await saved.headerValue('etag')));
  await request('PUT', path, { title: 'stale' }, 412, admin, { 'If-Match': stale });

  await prepareMail();
  const protectedState = await snapshot();
  assert.equal(protectedState[0].filter((sub) => sub.metadata.name.startsWith('qa-')).length, 4);
  assert.equal((await mailpit('messages')).total, 0);
  await post(path + '/verify-send', { recipient: 'one@example.invalid,two@example.invalid' }, 400);
  await click('send-test');
  await page.locator('form.send input[value=saved]').check();
  await page.locator('form.send input[type=email]').fill(recipient);
  await action('POST', path + '/verify-send', () => page.locator('form.send button[type=submit]').click());
  await post(path + '/verify-send', { recipient }, 429);
  await checkDelivery(1, login);
  for (const [index, reason] of authReasons.entries()) {
    if (!index) continue;
    await delay(10_100); // Respect the per-user SMTP rate limit.
    await post(templates + reason + '/verify-send', { recipient, title: '草稿 · ' + reason });
    await checkDelivery(index + 1, reason);
  }
  assert.deepEqual(await snapshot(), protectedState);
  assert.equal((await get(path)).template.spec.template.title, content.template.spec.template.title);
  console.log('Authentication tests: subscriptions, reasons and notifications unchanged');

  const english = await request('PUT', path, { language: 'en', title: 'Sign in' });
  assert.ok(english.template.metadata.name.startsWith('template-v2-'));
  await request('DELETE', path, undefined, 409);
  const backup = await download();
  assert.deepEqual(backup, await get(bundles));
  assert.equal(backup.items.length, 5);
  page.on('dialog', (dialog) => dialog.accept());
  await action('DELETE', path, () => click('restore'), 204);
  await page.getByTestId('restore').waitFor({ state: 'detached' });
  const restored = await get(path);
  assert.equal(restored.customized, false);
  assert.equal(restored.template.spec.template.title, content.defaultTemplate.title);
  const after = await download();
  assert.deepEqual(after.items, backup.items.filter((item) =>
    item.reasonTypeName !== login || item.language !== 'default'));
  const imported = await action('POST', bundles, () =>
    page.locator('input[type=file][accept*="json"]').setInputFiles({
      name: 'mail-templates.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(backup)),
    }));
  assert.equal((await imported.json()).imported, 5);
  assert.deepEqual(await get(bundles), backup);
  assert.deepEqual((await get(path)).template.spec.template, content.template.spec.template);
  assert.equal((await get(path + '?language=en')).template.spec.template.title, 'Sign in');
  assert.equal((await mailpit('messages')).total, 4);
  console.log('Console: in-place save, stale If-Match, restore and JSON round trip OK');
}

await mkdir(screenshots, { recursive: true });
await upgrade();
await permissions();
const browser = await chromium.launch();
try {
  const page = await browser.newPage({ locale: 'zh-CN', viewport: { width: 1600, height: 920 } });
  page.on('pageerror', (error) => console.error(error.message));
  await workbench(page);
} finally {
  await browser.close();
}
