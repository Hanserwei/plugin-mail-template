import { axiosInstance } from '@halo-dev/api-client';
import { expect, it, vi } from 'vitest';
import { listSystemProperties } from './systemProperties';

vi.mock('@halo-dev/api-client', () => ({ axiosInstance: { get: vi.fn() } }));

it('reads the variable catalog from the same Console endpoint without a local copy', async () => {
  const items = [{ name: 'from.server', type: 'string', description: 'From Halo' }];
  vi.mocked(axiosInstance.get).mockResolvedValue({ data: { items } });
  const signal = new AbortController().signal;
  expect(await listSystemProperties(signal)).toEqual(items);
  expect(axiosInstance.get).toHaveBeenCalledWith(
    '/apis/console.api.mail-template.halo.run/v1alpha1/system-properties',
    { signal },
  );
});
