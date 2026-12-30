const en = {
  title: 'Mail templates',
  properties: 'System variables',
  loading: 'Loading…',
  failed: 'Could not load system variables',
};

const translations: Record<string, typeof en> = {
  'zh-CN': {
    title: '邮件模板管理',
    properties: '系统变量',
    loading: '加载中…',
    failed: '系统变量加载失败',
  },
  'zh-TW': {
    title: '郵件範本管理',
    properties: '系統變數',
    loading: '載入中…',
    failed: '系統變數載入失敗',
  },
  en,
  es: {
    title: 'Plantillas de correo',
    properties: 'Variables del sistema',
    loading: 'Cargando…',
    failed: 'No se pudieron cargar las variables',
  },
};

export function messagesFor(locale: string) {
  return translations[locale] ?? en;
}
