import { viteConfig } from '@halo-dev/ui-plugin-bundler-kit/vite';

export default viteConfig({
  format: 'esm',
  targetHaloVersion: '2.28.0',
  vite: {
    build: {
      rolldownOptions: {
        output: {
          codeSplitting: {
            groups: [{ name: 'codemirror', test: /node_modules\/(@codemirror|@lezer)\// }],
          },
        },
      },
    },
  },
});
