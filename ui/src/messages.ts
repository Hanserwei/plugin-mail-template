const en = {
  title: 'Mail templates',
  status: 'Template editing is unavailable in this build',
  description: 'Your existing notification templates are unchanged.',
};

const translations: Record<string, typeof en> = {
  'zh-CN': {
    title: '邮件模板管理',
    status: '当前版本暂未开放模板编辑',
    description: '已有的通知模板保持原样。',
  },
  'zh-TW': {
    title: '郵件範本管理',
    status: '此版本尚未開放範本編輯',
    description: '現有的通知範本維持原樣。',
  },
  en,
  es: {
    title: 'Plantillas de correo',
    status: 'La edición de plantillas aún no está disponible en esta versión',
    description: 'Las plantillas de notificación existentes se mantienen sin cambios.',
  },
};

export function messagesFor(locale: string) {
  return translations[locale] ?? en;
}
