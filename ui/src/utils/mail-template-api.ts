import { axiosInstance, type NotificationTemplate, type ReasonType } from "@halo-dev/api-client";

const basePath = "/apis/console.api.mail-template.halo.run/v1alpha1";

export interface MailTemplateDetail {
  reasonType: ReasonType;
  template: NotificationTemplate | null;
  customized: boolean;
}

export interface MailTemplatePage {
  page: number;
  size: number;
  total: number;
  items: MailTemplateDetail[];
}

export interface MailTemplatePatch {
  title?: string;
  htmlBody?: string;
  rawBody?: string;
  language?: string;
}

export interface MailTemplateSystemProperty {
  name: string;
  type: string;
  description: string;
}

export const mailTemplateQueryKeys = {
  list: ["plugin-mail-template", "list"] as const,
  detail: (name?: string) => ["plugin-mail-template", "detail", name] as const,
  systemProperties: ["plugin-mail-template", "system-properties"] as const,
};

const templatePath = (name: string) => `${basePath}/mailtemplates/${encodeURIComponent(name)}`;

export const mailTemplateApi = {
  async list(page = 1, size = 20, signal?: AbortSignal) {
    const { data } = await axiosInstance.get<MailTemplatePage>(`${basePath}/mailtemplates`, {
      params: { page, size },
      signal,
    });
    return data;
  },

  async listAll(signal?: AbortSignal) {
    const items: MailTemplateDetail[] = [];
    let page = 1;
    let result: MailTemplatePage;
    do {
      result = await mailTemplateApi.list(page++, 20, signal);
      items.push(...result.items);
    } while (result.items.length > 0 && items.length < result.total);
    return items;
  },

  async get(name: string, signal?: AbortSignal) {
    const { data } = await axiosInstance.get<MailTemplateDetail>(templatePath(name), { signal });
    return data;
  },

  async update(name: string, patch: MailTemplatePatch) {
    const { data } = await axiosInstance.put<MailTemplateDetail>(templatePath(name), patch);
    return data;
  },

  async restore(name: string) {
    await axiosInstance.delete<void>(templatePath(name));
  },

  async validate(name: string, patch: MailTemplatePatch) {
    const { data } = await axiosInstance.post<{ valid: true }>(`${templatePath(name)}/validate`, patch);
    return data;
  },

  async verifySend(name: string) {
    await axiosInstance.post<void>(`${templatePath(name)}/verify-send`);
  },

  async systemProperties() {
    const { data } = await axiosInstance.get<{ items: MailTemplateSystemProperty[] }>(
      `${basePath}/system-properties`
    );
    return data.items;
  },
};
