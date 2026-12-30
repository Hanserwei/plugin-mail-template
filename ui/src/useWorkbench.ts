import { utils } from '@halo-dev/ui-shared';
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue';
import { onBeforeRouteLeave } from 'vue-router';
import {
  bundleLimit,
  bundleSize,
  contentOf,
  exportBundle,
  getTemplate,
  importBundle,
  listTemplates,
  problemOf,
  restoreTemplate,
  saveTemplate,
  validateTemplate,
  type Detail,
  type Draft,
  type Problem,
  type Versioned,
} from './api';
import { describe, useMessages } from './messages';

export function customizedLanguages(row: Detail) {
  if (row.customizedLanguages) return row.customizedLanguages;
  if (row.savedOverride) return [row.targetLanguage];
  return row.customized ? [row.sourceLanguage ?? row.targetLanguage] : [];
}

function hasPermission(action: 'manage' | 'verify') {
  return (
    !!utils.permission.getUserPermissions() &&
    utils.permission.has(['plugin:mail-template:' + action])
  );
}

export function useWorkbench() {
  const t = useMessages();
  const canManage = computed(() => hasPermission('manage'));
  const canVerify = computed(() => hasPermission('verify'));
  const rows = shallowRef<Detail[]>([]);
  const selected = ref('');
  const row = computed(() => rows.value.find((r) => r.reasonType.metadata.name === selected.value));
  const version = shallowRef<Versioned>();
  const detail = computed(() => version.value?.detail);
  const original = computed(
    () => detail.value?.savedOverride?.spec.template ?? detail.value?.template?.spec.template,
  );
  const draft = ref<Draft>();
  const dirty = computed(() => {
    const before = original.value;
    const after = draft.value;
    return (
      !!before &&
      !!after &&
      (before.title !== after.title ||
        (before.htmlBody ?? '') !== after.htmlBody ||
        (before.rawBody ?? '') !== after.rawBody)
    );
  });
  const lockReason = computed(() => {
    const state = detail.value?.overrideState;
    if (state === 'shadowed' || state === 'conflict' || state === 'recovering')
      return t.value[state];
  });
  const loading = ref(false);
  const reading = ref(false);
  const busy = ref<'save' | 'restore' | 'validate' | 'import' | 'export'>();
  const problem = shallowRef<Problem>();
  const notice = ref('');
  const error = computed(() => problem.value && describe(problem.value, t.value));

  function clearFeedback() {
    notice.value = '';
    problem.value = undefined;
  }

  watch(draft, clearFeedback, { deep: true, flush: 'sync' });

  function confirmLeave() {
    return !dirty.value || window.confirm(t.value.discard);
  }

  function beforeUnload(event: BeforeUnloadEvent) {
    if (!dirty.value) return;
    event.preventDefault();
    event.returnValue = true;
  }

  onBeforeRouteLeave(confirmLeave);
  onMounted(() => {
    window.addEventListener('beforeunload', beforeUnload);
    void refresh();
  });
  onBeforeUnmount(() => {
    window.removeEventListener('beforeunload', beforeUnload);
    listRequest?.abort();
    detailRequest?.abort();
  });

  let listRequest: AbortController | undefined;
  let detailRequest: AbortController | undefined;

  function accept(result: Versioned) {
    version.value = result;
    const { detail } = result;
    if (original.value) {
      draft.value = { language: detail.targetLanguage, ...contentOf(original.value) };
    }
    rows.value = rows.value.map((r) =>
      r.reasonType.metadata.name === selected.value ? detail : r,
    );
  }

  async function read(name: string, language?: string) {
    detailRequest?.abort();
    detailRequest = new AbortController();
    const { signal } = detailRequest;
    selected.value = name;
    reading.value = true;
    version.value = undefined;
    draft.value = undefined;
    clearFeedback();
    try {
      const result = await getTemplate(name, language, signal);
      if (!signal.aborted) accept(result);
    } catch (error) {
      if (!signal.aborted) problem.value = problemOf(error);
    } finally {
      if (!signal.aborted) reading.value = false;
    }
  }

  function select(name: string, language?: string) {
    if (name === selected.value && draft.value && language === draft.value.language) return;
    if (busy.value || loading.value || !confirmLeave()) return;
    void read(name, language);
  }

  async function refresh() {
    listRequest?.abort();
    listRequest = new AbortController();
    const { signal } = listRequest;
    loading.value = true;
    clearFeedback();
    try {
      const result = await listTemplates(signal);
      if (signal.aborted) return;
      rows.value = result;
      const next = row.value ?? result[0];
      if (next) {
        await read(
          next.reasonType.metadata.name,
          row.value ? draft.value?.language : firstLanguage(next),
        );
      } else {
        selected.value = '';
        version.value = undefined;
        draft.value = undefined;
      }
    } catch (error) {
      if (!signal.aborted) problem.value = problemOf(error);
    } finally {
      if (!signal.aborted) loading.value = false;
    }
  }

  function reload() {
    if (!busy.value && !loading.value && !reading.value && confirmLeave()) void refresh();
  }

  async function run(action: NonNullable<typeof busy.value>, task: () => Promise<void>) {
    if (busy.value || loading.value || reading.value) return;
    busy.value = action;
    clearFeedback();
    try {
      await task();
    } catch (error) {
      problem.value = problemOf(error);
      if (action === 'import')
        problem.value = { title: describe(problem.value, t.value) + ' ' + t.value.partialImport };
    } finally {
      busy.value = undefined;
    }
  }

  function save() {
    const etag = version.value?.etag;
    const content = draft.value;
    if (!canManage.value || lockReason.value || !etag || !content) return;
    return run('save', async () => {
      accept(await saveTemplate(selected.value, { ...content }, etag));
      notice.value = t.value.saved;
    });
  }

  function validate() {
    const content = draft.value;
    if (!canManage.value || lockReason.value || !content) return;
    return run('validate', async () => {
      const valid = await validateTemplate(selected.value, { ...content });
      if (valid) notice.value = t.value.valid;
      else problem.value = {};
    });
  }

  function restore() {
    const etag = version.value?.etag;
    const language = draft.value?.language;
    if (!canManage.value || !etag || !language || !detail.value || !canRestore(detail.value))
      return;
    if (!window.confirm(t.value.confirmRestore(language))) return;
    return run('restore', async () => {
      await restoreTemplate(selected.value, language, etag);
      await read(selected.value, language);
      notice.value = t.value.restored;
    });
  }

  function upload(file: File) {
    if (!canManage.value) return;
    return run('import', async () => {
      const json = file.size <= bundleLimit ? await file.text() : '';
      const count = bundleSize(json);
      if (count === undefined) {
        problem.value = { title: t.value.invalidBundle };
        return;
      }
      if (!confirmLeave() || !window.confirm(t.value.confirmImport(count))) return;
      const imported = await importBundle(json);
      await refresh();
      notice.value = t.value.imported(imported);
    });
  }

  return {
    rows,
    selected,
    row,
    detail,
    draft,
    dirty,
    lockReason,
    loading,
    reading,
    busy,
    problem,
    notice,
    error,
    canManage,
    canVerify,
    etag: computed(() => version.value?.etag),
    select,
    reload,
    save,
    validate,
    restore,
    upload,
    download: () => run('export', exportBundle),
  };
}

export function canRestore(row: Detail) {
  return ['managed', 'legacy', 'shadowed'].includes(row.overrideState);
}

export function firstLanguage(row: Detail) {
  return row.template ? row.targetLanguage : row.availableLanguages[0];
}
