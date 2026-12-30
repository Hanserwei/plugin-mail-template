import { axiosInstance } from '@halo-dev/api-client';
import { mount, enableAutoUnmount, flushPromises } from '@vue/test-utils';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import PreviewPanel from './components/PreviewPanel.vue';
import { previewDocument } from './preview';

const draft = { language: 'en', title: 'Draft', htmlBody: '<p>[[${name}]]</p>', rawBody: 'Text' };
const rendered = {
  renderedTitle: '<script>title</script>',
  renderedHtmlBody: '<p>From server</p>',
  renderedRawBody: '<b>Plain</b>',
};
const options = { props: { name: 'test', draft, properties: [], samples: '{}' } };

enableAutoUnmount(afterEach);
beforeEach(() => vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] }));
afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

it('strips active content, navigation and passive resource loads while retaining safe email styles', () => {
  const html =
    previewDocument(`<html><head><meta http-equiv="refresh" content="0;url=https://example.org">
    <style>p { color: red }</style><style>@import 'https://example.org';</style></head><body>
    <base href="//example.org"><form action="//example.org"><input autofocus></form>
    <a href="//example.org" onclick="alert(1)">Text</a><img src="a" srcset="b" onerror="alert(2)">
    <iframe srcdoc="x"></iframe><script>alert(3)</script>
    <p style="background:url(//example.org)">Safe</p></body></html>`);
  expect(html).toContain("default-src 'none'");
  expect(html).toContain("form-action 'none'");
  expect(html).toContain('p { color: red }');
  expect(html).toContain('<a>Text</a>');
  expect(html).not.toMatch(
    /example.org|<script|<iframe|<base|<form|src=|srcset|onclick|onerror|refresh/i,
  );
});

it('debounces the draft and binds only the rendered HTML to an empty sandbox', async () => {
  const post = vi.spyOn(axiosInstance, 'post').mockResolvedValue({ data: rendered });
  const wrapper = mount(PreviewPanel, options);
  await wrapper.setProps({ samples: '{"name":"Kit"}' });
  await wrapper.get('input[type=checkbox]').setValue(true);
  await vi.advanceTimersByTimeAsync(299);
  expect(post).not.toHaveBeenCalled();
  await vi.advanceTimersByTimeAsync(1);
  expect(post).toHaveBeenCalledOnce();
  expect(post).toHaveBeenCalledWith(
    expect.stringMatching(/\/test\/preview$/),
    { ...draft, variables: { name: 'Kit' }, includeFooter: true },
    expect.anything(),
  );
  const frame = wrapper.get('iframe');
  expect(frame.attributes('sandbox')).toBe('');
  expect(frame.attributes('referrerpolicy')).toBe('no-referrer');
  expect(frame.attributes('srcdoc')).toContain('<p>From server</p>');
  expect(frame.attributes('srcdoc')).not.toContain(draft.htmlBody);
  expect(wrapper.find('script').exists()).toBe(false);
  expect(wrapper.text()).toContain(rendered.renderedTitle);
  await wrapper.get('[data-testid=mobile]').trigger('click');
  expect(wrapper.get('.canvas').classes()).toContain('mobile');
  await wrapper.get('[data-testid=desktop]').trigger('click');
  expect(wrapper.get('.canvas').classes()).not.toContain('mobile');
  await wrapper.setProps({ raw: true });
  expect(wrapper.get('pre').text()).toBe(rendered.renderedRawBody);
  expect(wrapper.find('b').exists()).toBe(false);
  expect(post).toHaveBeenCalledOnce();
});

it('cancels older requests and ignores late responses even when transport ignores abort', async () => {
  let finish!: (value: { data: typeof rendered }) => void;
  const first = new Promise<{ data: typeof rendered }>((resolve) => {
    finish = resolve;
  });
  const post = vi
    .spyOn(axiosInstance, 'post')
    .mockReturnValueOnce(first)
    .mockResolvedValueOnce({ data: rendered });
  const wrapper = mount(PreviewPanel, options);
  await vi.advanceTimersByTimeAsync(300);
  const signal = post.mock.calls[0]?.[2]?.signal;
  await wrapper.setProps({ draft: { ...draft, title: 'New draft' } });
  expect(signal?.aborted).toBe(true);
  await vi.advanceTimersByTimeAsync(300);
  finish({ data: { ...rendered, renderedHtmlBody: 'obsolete' } });
  await flushPromises();
  expect(wrapper.get('iframe').attributes('srcdoc')).toContain('From server');
  await wrapper.setProps({ samples: '[1]' });
  await vi.advanceTimersByTimeAsync(300);
  expect(wrapper.find('iframe').exists()).toBe(false);
  expect(wrapper.get('[role=alert]').text()).toContain('JSON');
  expect(post).toHaveBeenCalledTimes(2);
  await wrapper.setProps({ samples: '{}' });
  await vi.advanceTimersByTimeAsync(300);
  wrapper.unmount();
  expect(post.mock.calls[2]?.[2]?.signal?.aborted).toBe(true);
});
