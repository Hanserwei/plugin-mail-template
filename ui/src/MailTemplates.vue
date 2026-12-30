<script setup lang="ts">
import {
  IconArrowDownLine,
  IconArrowUpLine,
  IconMessage,
  VButton,
  VPageHeader,
} from '@halo-dev/components';
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue';
import { listSystemProperties, type Property } from './api';
import LanguagePicker from './components/LanguagePicker.vue';
import TemplateEditor from './components/TemplateEditor.vue';
import TemplateList from './components/TemplateList.vue';
import { useMessages } from './messages';
import { useWorkbench } from './useWorkbench';

const t = useMessages();
const {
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
  etag,
  select,
  reload,
  save,
  validate,
  restore,
  upload,
  download,
} = useWorkbench();

const fileInput = ref<HTMLInputElement>();
const system = shallowRef<Property[]>([]);
const failed = ref(false);
let propertiesRequest: AbortController | undefined;
async function loadProperties() {
  propertiesRequest?.abort();
  propertiesRequest = new AbortController();
  const { signal } = propertiesRequest;
  failed.value = false;
  try {
    const properties = await listSystemProperties(signal);
    if (!signal.aborted) system.value = properties;
  } catch {
    if (!signal.aborted) failed.value = true;
  }
}
onMounted(loadProperties);
onBeforeUnmount(() => propertiesRequest?.abort());

function importFile(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (file) void upload(file);
}
</script>

<template>
  <VPageHeader :title="t.title">
    <template #icon><IconMessage /></template>
    <template #actions>
      <template v-if="canManage">
        <input
          ref="fileInput"
          type="file"
          hidden
          accept="application/json,.json"
          @change="importFile"
        />
        <VButton
          size="sm"
          data-testid="import"
          :loading="busy === 'import'"
          :disabled="!!busy || loading || reading"
          @click="fileInput?.click()"
        >
          <template #icon><IconArrowUpLine /></template>{{ t.importFile }}
        </VButton>
      </template>
      <VButton
        size="sm"
        data-testid="export"
        :loading="busy === 'export'"
        :disabled="!!busy || loading || reading"
        @click="download"
      >
        <template #icon><IconArrowDownLine /></template>{{ t.exportFile }}
      </VButton>
    </template>
  </VPageHeader>

  <div class="workspace">
    <TemplateList
      class="card"
      :rows="rows"
      :selected="selected"
      :loading="loading"
      :disabled="!!busy || loading"
      :reading="reading"
      @select="select"
      @reload="reload"
    />
    <section class="card detail" :aria-label="t.editor">
      <header v-if="row" class="mt-row">
        <div>
          <div class="mt-actions">
            <h2>{{ row.reasonType.spec?.displayName || selected }}</h2>
            <span v-if="dirty" class="mt-badge pending">{{ t.dirty }}</span>
          </div>
          <code class="mt-muted">{{ selected }}</code>
        </div>
        <LanguagePicker
          v-if="!reading"
          :detail="detail ?? row"
          :can-manage="canManage"
          :disabled="!!busy || loading"
          @select="select(selected, $event)"
        />
      </header>
      <p v-if="error" class="feedback mt-error" role="alert">{{ error }}</p>
      <p v-if="notice" class="feedback" role="status">{{ notice }}</p>
      <p v-if="reading || loading" class="mt-empty">{{ t.loading }}</p>
      <template v-else-if="detail && draft">
        <p v-if="lockReason" class="feedback warning">{{ lockReason }}</p>
        <p v-else-if="!etag && canManage" class="feedback warning">{{ t.noEtag }}</p>
        <p
          v-else-if="detail.sourceLanguage && detail.sourceLanguage !== draft.language"
          class="feedback"
        >
          {{ t.fallback(detail.sourceLanguage) }}
        </p>
        <TemplateEditor
          v-model="draft"
          :detail="detail"
          :dirty="dirty"
          :locked="!!lockReason"
          :can-manage="canManage"
          :can-verify="canVerify"
          :etag="etag"
          :busy="busy"
          :problem="problem"
          :system="system"
          :failed="failed"
          @reload-properties="loadProperties"
          @save="save"
          @restore="restore"
          @validate="validate"
          @sent="notice = t.sent"
        />
      </template>
      <p v-else-if="!error" class="mt-empty">{{ row ? t.missing : t.noSelection }}</p>
    </section>
  </div>
</template>

<style scoped>
.workspace {
  display: grid;
  grid-template-columns: clamp(15rem, 24%, 21rem) minmax(0, 1fr);
  grid-template-rows: minmax(0, 1fr);
  gap: 1rem;
  padding: var(--ui-page-padding-block) var(--ui-page-padding-inline);
  height: calc(100dvh - 4rem);
  min-height: 41rem;
  font-size: 0.875rem;
  line-height: 1.5;
  color: var(--ui-color-foreground);
}
.card {
  min-width: 0;
  border-radius: var(--ui-radius-xl);
  background: var(--ui-color-surface);
  border: 1px solid var(--ui-color-border);
  box-shadow: var(--ui-shadow-2xs);
}
.detail {
  display: flex;
  flex-direction: column;
  overflow: auto;
}
header {
  padding: 1rem 1.1rem;
  border-bottom: 1px solid var(--ui-color-border);
  flex-wrap: wrap;
  overflow-wrap: anywhere;
}
h2 {
  font-size: 1.0625rem;
  font-weight: 600;
}
code {
  font: 0.75rem/1.6 var(--ui-font-mono);
}
.feedback {
  padding: 0.6rem 1.1rem;
  background: var(--ui-color-surface-subtle);
  overflow-wrap: anywhere;
}
.feedback[role='status'] {
  color: var(--ui-color-success-strong);
}
.warning,
.pending {
  background: var(--ui-color-warning-soft);
  color: var(--ui-color-warning-strong);
}
@media (max-width: 800px) {
  .workspace {
    height: auto;
    gap: 0.75rem;
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto auto;
  }
  .detail {
    height: max(43rem, 90dvh);
  }
  header {
    padding: 0.75rem;
  }
}
</style>
