import { axiosInstance } from '@halo-dev/api-client';

export interface SystemProperty {
  name: string;
  type: string;
  description: string;
}

export async function listSystemProperties(signal?: AbortSignal): Promise<SystemProperty[]> {
  const { data } = await axiosInstance.get<{ items: SystemProperty[] }>(
    '/apis/console.api.mail-template.halo.run/v1alpha1/system-properties',
    { signal },
  );
  return data.items;
}
