<script setup lang="ts">
import {
  IconArrowLeftRightLine,
  IconCheck,
  IconCodeBoxLine,
  IconEye,
  IconHistoryLine,
  IconSave,
  IconSendPlaneFill,
  VButton,
} from '@halo-dev/components';
import { computed, nextTick, ref, watch } from 'vue';
import type { Content, Detail, Draft, Problem, Property } from '../api';
import { useMessages } from '../messages';
import { canRestore } from '../useWorkbench';
import { insertion } from '../variables';
import CodeField from './CodeField.vue';
import DiffPanel from './DiffPanel.vue';
import PreviewPanel from './PreviewPanel.vue';
import TestSendModal from './TestSendModal.vue';
import VariablesDrawer from './VariablesDrawer.vue';

const props = defineProps<{
  detail: Detail;
  canManage: boolean;
  canVerify: boolean;
  locked: boolean;
  dirty: boolean;
  etag?: string;
  busy?: string;
  problem?: Problem;
  system: Property[];
  failed: boolean;
}>();
const emit = defineEmits<{ validate: []; save: []; restore: []; sent: []; reloadProperties: [] }>();
const draft = defineModel<Draft>({ required: true });
const t = useMessages();
const title = ref<HTMLInputElement>();
const htmlEditor = ref<InstanceType<typeof CodeField>>();
const rawEditor = ref<InstanceType<typeof CodeField>>();
const notification = computed(() => props.detail.reasonType.spec?.properties ?? []);
const variables = computed(() => [...props.system, ...notification.value]);
const bodyFields = ['htmlBody', 'rawBody'] as const;
const field = ref<(typeof bodyFields)[number]>('htmlBody');
const lastFocus = ref<keyof Content>('htmlBody');
const panel = ref<'editor' | 'preview' | 'diff'>('editor');
const drawer = ref(false);
const sending = ref(false);
const samples = ref('{}');
const exact = computed(() => props.detail.targetLanguage === props.detail.sourceLanguage);
const editable = computed(() => props.canManage && !props.locked);
const disabled = computed(() => !!props.busy);
const readonly = computed(() => !editable.value || disabled.value);

function changeField(next: typeof field.value) {
  field.value = next;
  lastFocus.value = next;
  if (panel.value === 'diff') panel.value = 'editor';
}

watch(
  () => props.problem,
  async (issue) => {
    if (!issue?.field) return;
    panel.value = 'editor';
    if (issue.field === 'htmlBody' || issue.field === 'rawBody') changeField(issue.field);
    if (issue.field === 'title') {
      await nextTick();
      const offset = (issue.column ?? 1) - 1;
      title.value?.focus();
      title.value?.setSelectionRange(offset, offset + 1);
    }
  },
);

async function insert(name: string) {
  if (readonly.value) return;
  if (panel.value === 'diff') panel.value = 'editor';
  await nextTick();
  const input = title.value;
  if (lastFocus.value === 'title' && input) {
    const prefix = input.value.slice(0, input.selectionStart ?? 0);
    input.setRangeText(
      insertion(name, false, prefix),
      input.selectionStart ?? 0,
      input.selectionEnd ?? 0,
      'end',
    );
    draft.value.title = input.value;
    input.focus();
  } else {
    const editor = field.value === 'htmlBody' ? htmlEditor.value : rawEditor.value;
    editor?.insert(name);
  }
}
</script>

<template>
  <div class="editor">
    <div class="subject">
      <div class="mt-row">
        <label for="mail-subject">{{ t.subject }}</label>
        <VButton size="sm" variant="ghost" data-testid="variables" @click="drawer = true">
          <template #icon><IconCodeBoxLine /></template>{{ t.variables }}
        </VButton>
      </div>
      <input
        id="mail-subject"
        ref="title"
        v-model="draft.title"
        class="mt-input"
        :readonly="readonly"
        :aria-invalid="problem?.field === 'title'"
        autocomplete="off"
        @focus="lastFocus = 'title'"
      />
    </div>
    <div class="mt-row toolbar">
      <div class="mt-switch">
        <button
          v-for="mode in bodyFields"
          :key="mode"
          :aria-pressed="field === mode && panel !== 'diff'"
          :data-testid="mode"
          @click="changeField(mode)"
        >
          {{ t[mode] }}
        </button>
      </div>
      <div class="mt-actions">
        <button
          class="toggle"
          :aria-pressed="panel === 'diff'"
          data-testid="diff"
          @click="panel = panel === 'diff' ? 'editor' : 'diff'"
        >
          <IconArrowLeftRightLine />{{ t.diff }}
        </button>
        <button
          v-if="editable"
          class="toggle"
          :aria-pressed="panel === 'preview'"
          data-testid="preview"
          @click="panel = panel === 'preview' ? 'editor' : 'preview'"
        >
          <IconEye />{{ t.preview }}
        </button>
      </div>
    </div>
    <div class="panels" :class="{ split: panel === 'preview' }">
      <div v-show="panel !== 'diff'" class="source">
        <CodeField
          v-show="field === 'htmlBody'"
          ref="htmlEditor"
          v-model="draft.htmlBody"
          html-mode
          :label="t.htmlBody"
          :readonly="readonly"
          :variables="variables"
          :issue="problem?.field === 'htmlBody' ? problem : undefined"
          @focus="lastFocus = 'htmlBody'"
        />
        <CodeField
          v-show="field === 'rawBody'"
          ref="rawEditor"
          v-model="draft.rawBody"
          :label="t.rawBody"
          :readonly="readonly"
          :variables="variables"
          :issue="problem?.field === 'rawBody' ? problem : undefined"
          @focus="lastFocus = 'rawBody'"
        />
      </div>
      <PreviewPanel
        v-if="panel === 'preview' && editable"
        v-model:samples="samples"
        :name="detail.reasonType.metadata.name"
        :draft="draft"
        :properties="notification"
        :raw="field === 'rawBody'"
      />
      <DiffPanel v-if="panel === 'diff'" :detail="detail" :draft="draft" />
    </div>
    <footer class="mt-row">
      <VButton
        v-if="canManage && canRestore(detail)"
        variant="ghost"
        :disabled="disabled || !etag"
        :loading="busy === 'restore'"
        data-testid="restore"
        @click="emit('restore')"
      >
        <template #icon><IconHistoryLine /></template>{{ t.restore }}
      </VButton>
      <small v-else-if="editable" class="mt-muted">{{ t.completion }}</small>
      <span v-else class="mt-muted">{{ t.readOnly }}</span>
      <div class="mt-actions">
        <VButton
          v-if="editable"
          :disabled="disabled"
          :loading="busy === 'validate'"
          data-testid="validate"
          @click="emit('validate')"
        >
          <template #icon><IconCheck /></template>{{ t.validate }}
        </VButton>
        <VButton
          v-if="canVerify && !locked && (canManage || exact)"
          :disabled="disabled"
          data-testid="send-test"
          @click="sending = true"
        >
          <template #icon><IconSendPlaneFill /></template>{{ t.sendTest }}
        </VButton>
        <VButton
          v-if="editable"
          color="primary"
          :disabled="disabled || !etag || (!dirty && exact)"
          :loading="busy === 'save'"
          data-testid="save"
          @click="emit('save')"
        >
          <template #icon><IconSave /></template>{{ t.save }}
        </VButton>
      </div>
    </footer>
    <VariablesDrawer
      v-model:visible="drawer"
      :notification="notification"
      :system="system"
      :failed="failed"
      :readonly="readonly"
      @insert="insert"
      @reload="emit('reloadProperties')"
    />
    <TestSendModal
      v-if="sending && canVerify && !locked"
      :name="detail.reasonType.metadata.name"
      :can-edit="editable"
      :draft="draft"
      :samples="samples"
      :exact="exact"
      @close="sending = false"
      @sent="
        sending = false;
        emit('sent');
      "
    />
  </div>
</template>

<style scoped>
.editor {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  container-type: inline-size;
}
.subject {
  display: grid;
  gap: 0.375rem;
  padding: 0.75rem 1.1rem;
}
.subject label {
  font-weight: 500;
}
.toolbar,
footer {
  padding: 0.75rem 1.1rem;
  flex-wrap: wrap;
}
.toolbar {
  padding-top: 0;
}
.toggle {
  display: inline-flex;
  align-items: center;
  gap: 0.3rem;
  padding: 0.4rem 0.6rem;
  font-size: 0.8125rem;
  border-radius: var(--ui-radius-md);
  color: var(--ui-color-foreground-secondary);
}
.toggle:hover {
  background: var(--ui-color-surface-hover);
}
.toggle[aria-pressed='true'] {
  background: var(--ui-color-primary-soft);
  color: var(--ui-color-primary-strong);
}
.panels {
  flex: 1;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  grid-template-rows: minmax(0, 1fr);
  min-height: 15rem;
  border-block: 1px solid var(--ui-color-border);
}
.split {
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
}
.split .source {
  border-right: 1px solid var(--ui-color-border);
}
.source {
  min-height: 0;
  min-width: 0;
}
footer {
  min-height: 3.75rem;
}
@container (max-width: 54rem) {
  .split {
    grid-template-columns: minmax(0, 1fr);
  }
  .split .source {
    display: none;
  }
}
@container (max-width: 36rem) {
  .subject,
  .toolbar,
  footer {
    padding-inline: 0.75rem;
  }
  .toolbar,
  footer {
    gap: 0.5rem;
  }
  .toggle {
    padding-inline: 0.25rem;
  }
}
</style>
