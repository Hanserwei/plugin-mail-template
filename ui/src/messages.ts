import { useComponentsI18n } from '@halo-dev/components';
import { computed } from 'vue';
import type { Problem } from './api';
import en from './locales/en';
import zh from './locales/zh-CN';
import tw from './locales/zh-TW';
import es from './locales/es';

export type Messages = typeof en;

export function messagesFor(locale: string): Messages {
  if (locale === 'zh-TW') return tw;
  if (locale === 'es') return es;
  return locale.startsWith('zh') ? zh : en;
}

export function useMessages() {
  const { locale } = useComponentsI18n();
  return computed(() => messagesFor(locale.value));
}

export function describe(problem: Problem, t: Messages): string {
  const statusMessages: Record<number, string> = {
    401: t.forbidden,
    403: t.forbidden,
    404: t.missing,
    409: t.conflict,
    412: t.conflict,
    429: t.rateLimit,
    504: t.unknownDelivery,
  };
  const localized =
    problem.code && Object.hasOwn(t.errors, problem.code)
      ? t.errors[problem.code as keyof typeof t.errors]
      : undefined;
  const message = statusMessages[problem.status ?? 0] || localized || problem.title || t.failed;
  const field = problem.field === 'title' ? t.subject : problem.field && t[problem.field];
  return field && problem.line
    ? t.location(field, problem.line, problem.column ?? 1) + ' · ' + message
    : message;
}
