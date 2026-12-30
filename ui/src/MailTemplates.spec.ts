import { CompletionContext } from '@codemirror/autocomplete';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import { getComponentsLocale, setComponentsLocale } from '@halo-dev/components';
import { utils } from '@halo-dev/ui-shared';
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { nextTick } from 'vue';
import { createMemoryHistory, createRouter, RouterView } from 'vue-router';
import * as api from './api';
import MailTemplates from './MailTemplates.vue';
import { insertion, variableCompletions } from './variables';

// CodeMirror measures text ranges on the next animation frame. jsdom implements
// zero-sized geometry for elements only. Keep this fallback local to the editor suite.
Range.prototype.getClientRects ??= () => document.body.getClientRects();
Range.prototype.getBoundingClientRect ??= () => new DOMRect();

const locale = getComponentsLocale();
const originalPermissions = utils.permission.getUserPermissions();
const system = [{ name: 'catalog.example', type: 'string', description: 'From system endpoint' }];
const properties = [{ name: 'code', type: 'string', description: 'From reason' }];
const base = {
  language: 'default',
  title: 'Base title',
  htmlBody: '<b>Base</b>',
  rawBody: 'Plain',
};
const saved = { title: 'Saved', htmlBody: '<b>Saved</b>', rawBody: 'Hello\nWorld' };

function fixture(name = 'login', language = 'default'): api.Detail {
  const custom = name === 'login' && language === 'default';
  return {
    reasonType: {
      metadata: { name },
      spec: {
        displayName: name === 'login' ? 'Login code' : 'New reply',
        description: name === 'login' ? 'When signing in' : 'Discussion activity',
        properties,
      },
    },
    template: { spec: { template: custom ? { ...saved } : { ...base } } },
    customized: custom,
    targetLanguage: language,
    sourceLanguage: language === 'zh_CN' ? 'default' : language,
    availableLanguages: ['default', 'en'],
    overrideState: custom ? 'managed' : 'none',
    customizedLanguages: name === 'login' ? ['default'] : [],
    defaultTemplate: base,
  };
}

async function open(permissions: string[] = ['manage', 'verify']) {
  utils.permission.setUserPermissions(
    ['view', ...permissions].map((key) => 'plugin:mail-template:' + key),
  );
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/mail-template', component: MailTemplates },
      { path: '/elsewhere', component: { template: '<div />' } },
    ],
  });
  await router.push('/mail-template');
  await router.isReady();
  const wrapper = mount(RouterView, {
    attachTo: document.body,
    global: {
      plugins: [router],
      stubs: {
        teleport: true,
        Drawer: { props: ['visible'], template: '<aside v-if="visible"><slot /></aside>' },
      },
    },
  });
  await flushPromises();
  const button = (id: string) => wrapper.get(`[data-testid="${id}"]`);
  const subject = () => wrapper.get<HTMLInputElement>('#mail-subject');
  const editor = (index = 0) =>
    EditorView.findFromDOM(wrapper.findAll('.cm-editor')[index]!.element as HTMLElement)!;
  return { wrapper, router, button, subject, editor };
}

enableAutoUnmount(afterEach);
beforeEach(() => {
  setComponentsLocale('en');
  vi.spyOn(api, 'listTemplates').mockResolvedValue([fixture(), fixture('reply')]);
  vi.spyOn(api, 'getTemplate').mockImplementation(async (name, language) => ({
    detail: fixture(name, language),
    etag: '"initial"',
  }));
  vi.spyOn(api, 'listSystemProperties').mockResolvedValue(system);
  vi.spyOn(api, 'previewTemplate').mockRejectedValue(new Error('Unexpected preview'));
  vi.spyOn(window, 'confirm').mockReturnValue(false);
});

afterEach(() => {
  setComponentsLocale(locale);
  utils.permission.setUserPermissions(originalPermissions ?? []);
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it.each([
  { permissions: [], manage: false, verify: false },
  { permissions: ['verify'], manage: false, verify: true },
  { permissions: ['manage'], manage: true, verify: false },
  { permissions: ['manage', 'verify'], manage: true, verify: true },
])(
  'gates actions, form controls and CodeMirror for $permissions',
  async ({ permissions, manage, verify }) => {
    const { wrapper, editor, button, subject } = await open(permissions);
    for (const action of ['import', 'save', 'restore', 'preview', 'validate', 'add-language']) {
      expect(wrapper.find(`[data-testid="${action}"]`).exists(), action).toBe(manage);
    }
    expect(wrapper.find('[data-testid="send-test"]').exists()).toBe(verify);
    expect(wrapper.find('input[type=file]').exists()).toBe(manage);
    expect(subject().element.readOnly).toBe(!manage);
    expect(editor().state.readOnly).toBe(!manage);
    expect(editor(1).state.readOnly).toBe(!manage);
    const completion = new CompletionContext(editor().state, 0, true);
    expect(!!variableCompletions(completion, system, true)).toBe(manage);
    expect(wrapper.find('[data-testid=export]').exists()).toBe(true);
    await button('variables').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-insert]').exists()).toBe(manage);
    expect(wrapper.text()).toContain('From system endpoint');
    expect(wrapper.text()).toContain('From reason');
    expect(api.previewTemplate).not.toHaveBeenCalled();
  },
);

it('filters across languages, descriptions and names without discarding the open draft', async () => {
  const { wrapper, button, subject } = await open();
  await subject().setValue('Editing');
  await button('filter-custom').trigger('click');
  expect(wrapper.findAll('[data-reason]')).toHaveLength(1);
  expect(wrapper.get('[data-reason=login]').text()).toContain('Customized');
  await button('filter-base').trigger('click');
  expect(wrapper.get('[data-reason=reply]').text()).toContain('Discussion activity');
  expect(wrapper.find('[data-reason=login]').exists()).toBe(false);
  await button('filter-all').trigger('click');
  await wrapper.get('input[type=search]').setValue('DISCUSSION');
  expect(wrapper.findAll('[data-reason]')).toHaveLength(1);
  expect(subject().element.value).toBe('Editing');
  setComponentsLocale('zh-CN');
  await nextTick();
  expect(wrapper.text()).toContain('邮件模板管理');
  expect(subject().element.value).toBe('Editing');
  expect(api.getTemplate).toHaveBeenCalledOnce();
});

it('keeps all fields isolated until save, compares against the real default and rotates the ETag', async () => {
  const save = vi.spyOn(api, 'saveTemplate').mockImplementation(async (_, draft) => ({
    detail: { ...fixture(), template: { spec: { template: draft } } },
    etag: '"after"',
  }));
  const restore = vi.spyOn(api, 'restoreTemplate').mockResolvedValue();
  const { wrapper, button, editor, subject } = await open();
  expect(button('save').attributes('disabled')).toBeDefined();
  await subject().setValue('Changed');
  editor().dispatch({ changes: { from: 0, to: saved.htmlBody.length, insert: '<i>New</i>' } });
  await button('rawBody').trigger('click');
  editor(1).dispatch({ changes: { from: 0, to: saved.rawBody.length, insert: '' } });
  await button('diff').trigger('click');
  const diff = wrapper.get('.diff');
  expect(diff.text()).toContain('Base title');
  expect(diff.text()).toContain('<b>Base</b>');
  expect(diff.text()).toContain('<i>New</i>');
  expect(diff.find('i').exists()).toBe(false);
  expect(diff.text()).toContain('Plain');
  expect(save).not.toHaveBeenCalled();
  await button('save').trigger('click');
  await flushPromises();
  expect(save).toHaveBeenCalledWith(
    'login',
    { language: 'default', title: 'Changed', htmlBody: '<i>New</i>', rawBody: '' },
    '"initial"',
  );
  expect(wrapper.text()).not.toContain('Unsaved changes');
  await button('restore').trigger('click');
  expect(restore).not.toHaveBeenCalled();
  vi.mocked(window.confirm).mockReturnValue(true);
  await button('restore').trigger('click');
  await flushPromises();
  expect(restore).toHaveBeenCalledWith('login', 'default', '"after"');
});

it('switches to an independent fallback key without offering to restore or send its inherited version', async () => {
  const save = vi.spyOn(api, 'saveTemplate').mockRejectedValue({ response: { status: 412 } });
  const { wrapper, button, subject } = await open();
  await button('add-language').trigger('click');
  await wrapper.get('.new-language input').setValue('zh_CN');
  await wrapper.get('.new-language').trigger('submit');
  await flushPromises();
  expect(api.getTemplate).toHaveBeenLastCalledWith('login', 'zh_CN', expect.any(AbortSignal));
  expect(wrapper.text()).toContain('Using content from default');
  expect(wrapper.find('[data-testid=restore]').exists()).toBe(false);
  await subject().setValue('Chinese');
  await button('save').trigger('click');
  await flushPromises();
  expect(save).toHaveBeenCalledWith(
    'login',
    expect.objectContaining({ language: 'zh_CN' }),
    '"initial"',
  );
  expect(wrapper.get('[role=alert]').text()).toContain('conflict');
  expect(subject().element.value).toBe('Chinese');
  expect(wrapper.text()).toContain('Unsaved changes');
  await button('send-test').trigger('click');
  expect(wrapper.get('input[value=saved]').attributes('disabled')).toBeDefined();
});

it('prompts for navigation, reload, language and reason changes only while dirty', async () => {
  const { wrapper, button, router, subject } = await open();
  const unload = () => window.dispatchEvent(new Event('beforeunload', { cancelable: true }));
  expect(unload()).toBe(true);
  await subject().setValue('In progress');
  expect(unload()).toBe(false);
  await wrapper.get('select').setValue('en');
  expect(wrapper.get<HTMLSelectElement>('select').element.value).toBe('default');
  await wrapper.get('[data-reason=reply]').trigger('click');
  await button('reload').trigger('click');
  await router.push('/elsewhere');
  expect(window.confirm).toHaveBeenCalledTimes(4);
  expect(router.currentRoute.value.path).toBe('/mail-template');
  expect(api.getTemplate).toHaveBeenCalledOnce();
  expect(subject().element.value).toBe('In progress');
  await subject().setValue('Saved');
  expect(unload()).toBe(true);
  await wrapper.get('select').setValue('en');
  await flushPromises();
  expect(window.confirm).toHaveBeenCalledTimes(4);
  expect(subject().element.value).toBe(base.title);
  await subject().setValue('Unsaved');
  vi.mocked(window.confirm).mockReturnValue(true);
  await router.push('/elsewhere');
  await nextTick();
  expect(unload()).toBe(true);
});

it('only accepts the latest detail when switching quickly between notifications', async () => {
  const { wrapper, subject } = await open();
  let finish!: (data: api.Versioned) => void;
  const get = vi.mocked(api.getTemplate);
  get.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    }),
  );
  await wrapper.get('[data-reason=reply]').trigger('click');
  const signal = get.mock.calls.at(-1)?.[2];
  await wrapper.get('[data-reason=login]').trigger('click');
  expect(signal?.aborted).toBe(true);
  finish({ detail: fixture('reply'), etag: '"stale"' });
  await flushPromises();
  expect(subject().element.value).toBe('Saved');
});

it('selects the failing tab and highlights the one-based gutter and source location, clearing it on edit', async () => {
  const validate = vi
    .spyOn(api, 'validateTemplate')
    .mockRejectedValueOnce({
      response: {
        status: 400,
        data: { title: 'Bad syntax', field: 'rawBody', line: 2, column: 3 },
      },
    })
    .mockResolvedValue(true);
  const { wrapper, button, editor } = await open();
  await button('validate').trigger('click');
  await flushPromises();
  await new Promise<number>(requestAnimationFrame);
  expect(validate).toHaveBeenCalledWith('login', { ...saved, language: 'default' });
  expect(button('rawBody').attributes('aria-pressed')).toBe('true');
  expect(wrapper.get('.cm-gutterElement.mt-invalid-line').text()).toBe('2');
  expect(wrapper.get('.cm-line.mt-invalid-line').text()).toBe('World');
  expect(wrapper.get('[role=alert]').text()).toContain('line 2, column 3');
  expect(editor(1).state.selection.main.head).toBe(8);
  editor(1).dispatch({ changes: { from: 0, insert: 'A' } });
  await nextTick();
  expect(wrapper.find('.mt-invalid-line').exists()).toBe(false);
  await button('validate').trigger('click');
  await flushPromises();
  expect(wrapper.text()).toContain('Template syntax is valid');
});
it('inserts variables at the saved cursor or selection in the subject, HTML and plain text', async () => {
  const { button, wrapper, subject, editor } = await open();
  const insert = async (key: string) => {
    await button('variables').trigger('click');
    await wrapper.get(`[data-insert="${key}"]`).trigger('click');
    await nextTick();
  };
  subject().element.focus();
  subject().element.setSelectionRange(0, 2);
  await insert('catalog.example');
  expect(subject().element.value).toBe('[(${catalog.example})]ved');
  await button('htmlBody').trigger('click');
  editor().dispatch({ selection: { anchor: 3, head: 8 } });
  await insert('code');
  expect(editor().state.doc.toString()).toBe('<b>[[${code}]]</b>');
  await button('rawBody').trigger('click');
  editor(1).dispatch({ selection: { anchor: 5 } });
  await insert('code');
  expect(editor(1).state.doc.toString()).toBe('Hello[(${code})]\nWorld');
  expect(wrapper.text()).toContain('Unsaved changes');
});

it('copies the server expression without changing read-only content', async () => {
  const writeText = vi.fn().mockResolvedValue(undefined);
  vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
  const { button, wrapper } = await open([]);
  await button('variables').trigger('click');
  await wrapper.get('.variable button').trigger('click');
  expect(writeText).toHaveBeenCalledWith('${code}');
  expect(wrapper.text()).not.toContain('Unsaved changes');
});

it('completes dynamic names in HTML attributes and inline text without duplicating delimiters', async () => {
  expect(insertion('code', true, 'th:text="')).toBe('${code}');
  expect(insertion('code', false, '[(')).toBe('${code}');
  const { editor } = await open();
  const view = editor();
  for (const [input, expected] of [
    ['<b th:text="${co}">', '<b th:text="${code}">'],
    ['<p>${co</p>', '<p>[[${code}]]</p>'],
    ['<p>[[${co}]]</p>', '<p>[[${code}]]</p>'],
  ] as const) {
    view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: input } });
    const cursor = input.indexOf('co') + 2;
    const match = variableCompletions(
      new CompletionContext(view.state, cursor, false),
      [...properties, ...system],
      true,
    )!;
    expect(match.options.map((option) => option.label)).toEqual(['code', 'catalog.example']);
    const option = match.options[0]!;
    if (typeof option.apply !== 'function') throw new Error('Expected a completion handler');
    option.apply(view, option, match.from, cursor);
    expect(view.state.doc.toString()).toBe(expected);
  }
  expect(
    variableCompletions(
      new CompletionContext(EditorState.create({ doc: 'x' }), 1, false),
      system,
      true,
    ),
  ).toBeNull();
});

it('sends a draft to one recipient and omits all content fields when sending the saved version', async () => {
  const send = vi.spyOn(api, 'verifySend').mockResolvedValue();
  const { wrapper, button, subject } = await open();
  await subject().setValue('Unsaved');
  await button('preview').trigger('click');
  await wrapper.get('textarea').setValue('{"code":"abc"}');
  await button('send-test').trigger('click');
  await wrapper.get('input[type=email]').setValue('tester@example.invalid');
  await wrapper.get('form.send').trigger('submit');
  await flushPromises();
  expect(send).toHaveBeenCalledWith('login', {
    ...saved,
    language: 'default',
    title: 'Unsaved',
    variables: { code: 'abc' },
    recipient: 'tester@example.invalid',
  });
  await button('send-test').trigger('click');
  await wrapper.get('input[value=saved]').setValue();
  await wrapper.get('form.send').trigger('submit');
  await flushPromises();
  expect(send).toHaveBeenLastCalledWith('login', {
    language: 'default',
    variables: { code: 'abc' },
  });
  expect(wrapper.text()).toContain('Unsaved changes');
});

it('allows verify without manage to test only the saved version and does not retry unknown delivery', async () => {
  const send = vi.spyOn(api, 'verifySend').mockRejectedValue({ response: { status: 504 } });
  const { wrapper, button } = await open(['verify']);
  await button('send-test').trigger('click');
  expect(wrapper.find('input[value=draft]').exists()).toBe(false);
  await wrapper.get('form.send').trigger('submit');
  await flushPromises();
  expect(send).toHaveBeenCalledOnce();
  expect(send).toHaveBeenCalledWith('login', { language: 'default', variables: {} });
  expect(wrapper.get('[role=alert]').text()).toContain('unknown');
});

it('refuses invalid or unconfirmed imports, then reloads after an accepted backup', async () => {
  const upload = vi.spyOn(api, 'importBundle').mockResolvedValue(1);
  const { wrapper, subject } = await open();
  const input = wrapper.get<HTMLInputElement>('input[type=file]');
  const json = JSON.stringify({
    apiVersion: 'mail-template.halo.run/v1',
    items: [{ ...base, reasonTypeName: 'login' }],
  });
  async function choose(text: string) {
    Object.defineProperty(input.element, 'files', {
      configurable: true,
      value: [{ size: text.length, text: async () => text }],
    });
    await input.trigger('change');
    await flushPromises();
  }
  await choose('not-json');
  expect(wrapper.get('[role=alert]').text()).toContain('8 MiB');
  await subject().setValue('Unsaved');
  await choose(json);
  expect(upload).not.toHaveBeenCalled();
  expect(subject().element.value).toBe('Unsaved');
  vi.mocked(window.confirm).mockReturnValue(true);
  await choose(json);
  expect(upload).toHaveBeenCalledWith(json);
  expect(api.listTemplates).toHaveBeenCalledTimes(2);
  expect(subject().element.value).toBe('Saved');
  expect(wrapper.text()).toContain('Imported 1');
});

it('protects a shadowed override and compares its saved content with the active default', async () => {
  const row = fixture();
  row.savedOverride = row.template;
  row.template = { spec: { template: base } };
  row.overrideState = 'shadowed';
  row.customized = false;
  vi.mocked(api.getTemplate).mockResolvedValueOnce({ detail: row, etag: '"newer"' });
  const { wrapper, button, subject } = await open();
  expect(subject().element.value).toBe('Saved');
  expect(subject().element.readOnly).toBe(true);
  expect(wrapper.find('[data-testid=save]').exists()).toBe(false);
  expect(wrapper.find('[data-testid=send-test]').exists()).toBe(false);
  await button('diff').trigger('click');
  expect(wrapper.get('.diff').text()).toContain('Saved override');
  expect(wrapper.get('.diff').text()).toContain('Base title');
});

it('does not write without an ETag', async () => {
  vi.mocked(api.getTemplate).mockResolvedValueOnce({ detail: fixture() });
  const { button, wrapper, subject } = await open();
  await subject().setValue('No version');
  expect(wrapper.text()).toContain('Missing version');
  expect(button('save').attributes('disabled')).toBeDefined();
  expect(button('restore').attributes('disabled')).toBeDefined();
});
it('previews every unsaved field and cancels the in-flight render when switching templates', async () => {
  const save = vi.spyOn(api, 'saveTemplate');
  const preview = vi.mocked(api.previewTemplate).mockReturnValue(new Promise(() => {}));
  const { button, editor, subject, wrapper } = await open();
  await subject().setValue('Unpublished');
  editor().dispatch({ changes: { from: 0, insert: 'HTML ' } });
  editor(1).dispatch({ changes: { from: 0, insert: 'Text ' } });
  await button('preview').trigger('click');
  await wrapper.get('textarea').setValue('{"code":0}');
  await vi.waitFor(() => expect(preview).toHaveBeenCalledOnce());
  expect(preview).toHaveBeenCalledWith(
    'login',
    {
      title: 'Unpublished',
      htmlBody: 'HTML ' + saved.htmlBody,
      rawBody: 'Text ' + saved.rawBody,
      language: 'default',
      variables: { code: 0 },
      includeFooter: false,
    },
    expect.any(AbortSignal),
  );
  expect(save).not.toHaveBeenCalled();
  vi.mocked(window.confirm).mockReturnValue(true);
  await wrapper.get('[data-reason=reply]').trigger('click');
  await flushPromises();
  expect(preview.mock.calls[0]?.[2].aborted).toBe(true);
  expect(subject().element.value).toBe(base.title);
});

it('marks a notification as customized even when its active language is still the default', async () => {
  const row = { ...fixture('reply'), customizedLanguages: ['en'] };
  vi.mocked(api.listTemplates).mockResolvedValueOnce([fixture(), row]);
  const { wrapper, button } = await open([]);
  await button('filter-custom').trigger('click');
  expect(wrapper.findAll('[data-reason]')).toHaveLength(2);
  expect(wrapper.get('[data-reason=reply]').text()).toContain('Customized');
});
