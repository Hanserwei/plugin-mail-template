import { getComponentsLocale, IconMessage } from '@halo-dev/components';
import { definePlugin } from '@halo-dev/ui-shared';
import { markRaw } from 'vue';
import { messagesFor } from './messages';
import './workbench.css';

const title = messagesFor(getComponentsLocale()).title;

export default definePlugin({
  routes: [
    {
      parentName: 'ToolsRoot',
      route: {
        path: '/mail-template',
        name: 'MailTemplate',
        component: () => import('./MailTemplates.vue'),
        meta: {
          title,
          searchable: true,
          hideFooter: true,
          permissions: ['plugin:mail-template:view'],
          menu: {
            name: title,
            icon: markRaw(IconMessage),
            priority: 0,
          },
        },
      },
    },
  ],
});
