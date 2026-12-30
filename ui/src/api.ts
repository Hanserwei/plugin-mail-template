import { axiosInstance } from '@halo-dev/api-client';
import type { AxiosResponse } from 'axios';

const root = '/apis/console.api.mail-template.halo.run/v1alpha1';
const templates = root + '/mailtemplates';
const bundles = root + '/mailtemplatebundles';
const item = (name: string) => templates + '/' + encodeURIComponent(name);
// Handle problem+json inline, including errors produced while typing.
const options = (signal?: AbortSignal) => ({ signal, mute: true });

export interface Property {
  name: string;
  type: string;
  description?: string;
  optional?: boolean;
}

export interface ReasonType {
  metadata: { name: string };
  spec?: { displayName: string; description: string; properties?: Property[] };
}

export interface Content {
  title: string;
  htmlBody: string;
  rawBody: string;
}

export type Draft = Content & { language: string };
export type Variables = Record<string, unknown>;
export type Simulation = Draft & { variables: Variables; includeFooter: boolean };
export type TestMail = (Draft | { language: string }) & {
  recipient?: string;
  variables: Variables;
};
type StoredContent = { title: string; htmlBody?: string | null; rawBody?: string | null };
type Template = { spec: { template: StoredContent } };

export interface Detail {
  reasonType: ReasonType;
  template?: Template | null;
  customized: boolean;
  availableLanguages: string[];
  customizedLanguages?: string[];
  targetLanguage: string;
  sourceLanguage?: string | null;
  overrideState: 'none' | 'legacy' | 'managed' | 'shadowed' | 'conflict' | 'recovering';
  savedOverride?: Template | null;
  defaultTemplate?: (StoredContent & { language: string }) | null;
}

export type Versioned = { detail: Detail; etag?: string };

export interface Preview {
  renderedTitle: string;
  renderedHtmlBody: string;
  renderedRawBody: string;
  targetLanguage: string;
  sourceLanguage: string;
  warnings: string[];
}

export interface Problem {
  status?: number;
  code?: string;
  title?: string;
  field?: keyof Content;
  line?: number;
  column?: number;
}

export function problemOf(error: unknown): Problem {
  const response = (error as { response?: AxiosResponse<Problem> })?.response;
  const data = response?.data;
  return { ...(typeof data === 'object' ? data : {}), status: response?.status ?? data?.status };
}

export function contentOf(content: StoredContent): Content {
  return { title: content.title, htmlBody: content.htmlBody ?? '', rawBody: content.rawBody ?? '' };
}

export async function listSystemProperties(signal?: AbortSignal): Promise<Property[]> {
  const { data } = await axiosInstance.get<{ items: Property[] }>(
    root + '/system-properties',
    options(signal),
  );
  return data.items;
}

export async function listTemplates(signal: AbortSignal): Promise<Detail[]> {
  const rows: Detail[] = [];
  for (let page = 1; !signal.aborted; page++) {
    const { data } = await axiosInstance.get<{ items: Detail[]; total: number }>(templates, {
      ...options(signal),
      params: { page, size: 100 },
    });
    rows.push(...data.items);
    if (!data.items.length || rows.length >= data.total) break;
  }
  return rows;
}

function versioned({ data, headers }: AxiosResponse<Detail>): Versioned {
  return { detail: data, etag: headers.etag };
}

export async function getTemplate(name: string, language?: string, signal?: AbortSignal) {
  return versioned(
    await axiosInstance.get<Detail>(item(name), {
      ...options(signal),
      params: { language },
    }),
  );
}

export async function saveTemplate(name: string, draft: Draft, etag: string) {
  return versioned(
    await axiosInstance.put<Detail>(item(name), draft, {
      ...options(),
      headers: { 'If-Match': etag },
    }),
  );
}

export async function restoreTemplate(name: string, language: string, etag: string) {
  await axiosInstance.delete(item(name), {
    ...options(),
    params: { language },
    headers: { 'If-Match': etag },
  });
}

export async function validateTemplate(name: string, draft: Draft) {
  const { data } = await axiosInstance.post<{ valid: boolean }>(
    item(name) + '/validate',
    draft,
    options(),
  );
  return data.valid;
}

export async function previewTemplate(name: string, draft: Simulation, signal: AbortSignal) {
  const { data } = await axiosInstance.post<Preview>(
    item(name) + '/preview',
    draft,
    options(signal),
  );
  return data;
}

export async function verifySend(name: string, mail: TestMail) {
  await axiosInstance.post(item(name) + '/verify-send', mail, options());
}

export async function exportBundle() {
  const { data } = await axiosInstance.get(bundles, options());
  const url = URL.createObjectURL(new Blob([JSON.stringify(data)], { type: 'application/json' }));
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = 'mail-templates.json';
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export const bundleLimit = 8 * 1024 * 1024;

export function bundleSize(text: string): number | undefined {
  try {
    const bundle = JSON.parse(text);
    if (
      bundle?.apiVersion === 'mail-template.halo.run/v1' &&
      Array.isArray(bundle.items) &&
      bundle.items.length <= 500
    )
      return bundle.items.length;
  } catch {
    // The file is not valid JSON.
  }
}

export async function importBundle(json: string) {
  // Preserve the original JSON so the strict server decoder can also reject duplicate keys.
  const { data } = await axiosInstance.post<{ imported: number }>(bundles, json, {
    ...options(),
    headers: { 'Content-Type': 'application/json' },
  });
  return data.imported;
}
