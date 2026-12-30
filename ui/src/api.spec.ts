import { axiosInstance } from '@halo-dev/api-client';
import { afterEach, expect, it, vi } from 'vitest';
import {
  bundleSize,
  exportBundle,
  getTemplate,
  importBundle,
  listSystemProperties,
  listTemplates,
  previewTemplate,
  problemOf,
  restoreTemplate,
  saveTemplate,
  validateTemplate,
  verifySend,
} from './api';

const root = '/apis/console.api.mail-template.halo.run/v1alpha1';
const item = root + '/mailtemplates/a%2Fb%20c';
const name = 'a/b c';
const draft = { language: 'zh_CN', title: 'Title', htmlBody: '', rawBody: 'body' };
const etag = '"a1"';
const signal = new AbortController().signal;
afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

it('loads catalog properties from the API and searches beyond the first list page', async () => {
  const get = vi.spyOn(axiosInstance, 'get');
  const variables = [{ name: 'from.server', type: 'string', description: 'From Halo' }];
  get
    .mockResolvedValueOnce({ data: { items: variables } })
    .mockResolvedValueOnce({ data: { items: ['first'], total: 2 } })
    .mockResolvedValueOnce({ data: { items: ['next'], total: 2 } });
  expect(await listSystemProperties(signal)).toEqual(variables);
  expect(get).toHaveBeenCalledWith(
    root + '/system-properties',
    expect.objectContaining({ signal }),
  );
  expect(await listTemplates(signal)).toEqual(['first', 'next']);
  expect(get).toHaveBeenLastCalledWith(
    root + '/mailtemplates',
    expect.objectContaining({ params: { page: 2, size: 100 } }),
  );
});

it('encodes path segments and passes quoted detail ETags along with the selected language', async () => {
  const get = vi.spyOn(axiosInstance, 'get').mockResolvedValue({ data: {}, headers: { etag } });
  const put = vi
    .spyOn(axiosInstance, 'put')
    .mockResolvedValue({ data: {}, headers: { etag: '"b2"' } });
  const remove = vi.spyOn(axiosInstance, 'delete').mockResolvedValue({});
  expect((await getTemplate(name, 'zh_CN', signal)).etag).toBe(etag);
  expect(get).toHaveBeenCalledWith(
    item,
    expect.objectContaining({ signal, params: { language: 'zh_CN' } }),
  );
  expect((await saveTemplate(name, draft, etag)).etag).toBe('"b2"');
  expect(put).toHaveBeenCalledWith(
    item,
    draft,
    expect.objectContaining({ headers: { 'If-Match': etag } }),
  );
  await restoreTemplate(name, 'zh_CN', '"b2"');
  expect(remove).toHaveBeenCalledWith(
    item,
    expect.objectContaining({
      params: { language: 'zh_CN' },
      headers: { 'If-Match': '"b2"' },
    }),
  );
});

it('uses flat payloads and never leaks simulation-only parameters to validate or verify-send', async () => {
  const post = vi.spyOn(axiosInstance, 'post').mockResolvedValue({ data: { valid: true } });
  expect(await validateTemplate(name, draft)).toBe(true);
  expect(post).toHaveBeenLastCalledWith(item + '/validate', draft, expect.anything());
  const request = { ...draft, includeFooter: true, variables: { code: '123' } };
  await previewTemplate(name, request, signal);
  expect(post).toHaveBeenLastCalledWith(
    item + '/preview',
    request,
    expect.objectContaining({ signal }),
  );
  const saved = { language: 'zh_CN', variables: {} };
  await verifySend(name, saved);
  expect(post).toHaveBeenLastCalledWith(item + '/verify-send', saved, expect.anything());
});

it('keeps server validation locations and HTTP conflict status', () => {
  const data = { code: 'INVALID', title: 'Bad expression', field: 'rawBody', line: 3, column: 4 };
  expect(problemOf({ response: { status: 422, data } })).toEqual({ status: 422, ...data });
  expect(problemOf({ response: { status: 412 } })).toEqual({ status: 412 });
});

it('imports original JSON and only downloads the server bundle', async () => {
  const bundle = {
    apiVersion: 'mail-template.halo.run/v1',
    items: [{ ...draft, reasonTypeName: name }],
  };
  const json = JSON.stringify(bundle);
  expect(bundleSize(json)).toBe(1);
  expect(bundleSize('{')).toBeUndefined();
  expect(bundleSize('{"items":[]}')).toBeUndefined();
  expect(bundleSize(JSON.stringify({ ...bundle, items: Array(501).fill({}) }))).toBeUndefined();
  const post = vi.spyOn(axiosInstance, 'post').mockResolvedValue({ data: { imported: 1 } });
  expect(await importBundle(json)).toBe(1);
  expect(post).toHaveBeenCalledWith(
    root + '/mailtemplatebundles',
    json,
    expect.objectContaining({
      headers: { 'Content-Type': 'application/json' },
    }),
  );
  const get = vi.spyOn(axiosInstance, 'get').mockResolvedValue({ data: bundle });
  vi.useFakeTimers();
  const create = vi.fn().mockReturnValue('blob:mail');
  const revoke = vi.fn();
  vi.stubGlobal('URL', { createObjectURL: create, revokeObjectURL: revoke });
  const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    expect(this.download).toBe('mail-templates.json');
    expect(this.href).toBe('blob:mail');
  });
  await exportBundle();
  expect(get).toHaveBeenCalledWith(root + '/mailtemplatebundles', expect.anything());
  expect(create).toHaveBeenCalledWith(
    expect.objectContaining({ type: 'application/json', size: json.length }),
  );
  expect(download).toHaveBeenCalledOnce();
  vi.runAllTimers();
  expect(revoke).toHaveBeenCalledWith('blob:mail');
  vi.unstubAllGlobals();
});
