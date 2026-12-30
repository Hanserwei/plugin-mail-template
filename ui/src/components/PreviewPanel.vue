<script setup lang="ts">
import { IconComputer, IconPhone } from '@halo-dev/components';
import { computed, ref, shallowRef, watch } from 'vue';
import {
  previewTemplate,
  problemOf,
  type Draft,
  type Preview,
  type Problem,
  type Property,
} from '../api';
import { describe, useMessages } from '../messages';
import { previewDocument } from '../preview';
import { parseSamples } from '../variables';

const props = defineProps<{ name: string; draft: Draft; properties: Property[]; raw?: boolean }>();
const samples = defineModel<string>('samples', { required: true });
const t = useMessages();
const mobile = ref(window.innerWidth <= 640);
const footer = ref(false);
const result = shallowRef<Preview>();
const problem = shallowRef<Problem>();
const variables = computed(() => parseSamples(samples.value));
const srcdoc = computed(() => previewDocument(result.value?.renderedHtmlBody ?? ''));

watch(
  () => ({
    ...props.draft,
    variables: variables.value,
    includeFooter: footer.value,
    name: props.name,
  }),
  ({ name, variables, ...draft }, _, onCleanup) => {
    result.value = undefined;
    problem.value = undefined;
    if (!variables) return;
    const controller = new AbortController();
    const { signal } = controller;
    const timer = setTimeout(async () => {
      try {
        const rendered = await previewTemplate(name, { ...draft, variables }, signal);
        if (!signal.aborted) result.value = rendered;
      } catch (error) {
        if (!signal.aborted) problem.value = problemOf(error);
      }
    }, 300);
    onCleanup(() => {
      clearTimeout(timer);
      controller.abort();
    });
  },
  { immediate: true },
);
</script>

<template>
  <section class="preview" :aria-label="t.preview">
    <div class="mt-row controls">
      <strong>{{ t.preview }}</strong>
      <div class="mt-switch">
        <button :aria-pressed="!mobile" data-testid="desktop" @click="mobile = false">
          <IconComputer /> {{ t.desktop }}
        </button>
        <button :aria-pressed="mobile" data-testid="mobile" @click="mobile = true">
          <IconPhone /> {{ t.mobile }}
        </button>
      </div>
    </div>
    <div class="mt-row options">
      <details>
        <summary>{{ t.samples }}</summary>
        <p class="mt-muted">{{ t.samplesHelp }}</p>
        <code>{{ properties.map((property) => property.name).join(', ') }}</code>
        <textarea
          v-model="samples"
          spellcheck="false"
          rows="4"
          class="mt-input"
          :aria-label="t.samples"
        />
      </details>
      <label><input v-model="footer" type="checkbox" /> {{ t.footer }}</label>
    </div>
    <p v-if="!variables" class="mt-error" role="alert">{{ t.invalidSamples }}</p>
    <p v-else-if="problem" class="mt-error" role="alert">{{ describe(problem, t) }}</p>
    <p v-else-if="!result" class="mt-empty" role="status">{{ t.loading }}</p>
    <template v-else>
      <p class="subject">{{ result.renderedTitle }}</p>
      <div class="canvas" :class="{ mobile }">
        <pre v-if="raw">{{ result.renderedRawBody || t.noBody }}</pre>
        <iframe
          v-else-if="result.renderedHtmlBody"
          sandbox=""
          referrerpolicy="no-referrer"
          :title="t.preview"
          :srcdoc="srcdoc"
        />
        <p v-else class="mt-empty">{{ t.noBody }}</p>
      </div>
    </template>
    <small class="mt-muted">{{ t.previewHint }}</small>
  </section>
</template>

<style scoped>
.preview {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  padding: 0.85rem;
  gap: 0.75rem;
}
.controls,
.options {
  flex-wrap: wrap;
}
.options {
  align-items: start;
  font-size: 0.8125rem;
}
.options label,
summary {
  cursor: pointer;
}
summary {
  color: var(--ui-color-primary-strong);
  font-weight: 500;
}
details[open] {
  width: 100%;
}
details p {
  margin-block: 0.5rem;
}
textarea {
  display: block;
  margin-top: 0.5rem;
  font-family: var(--ui-font-mono);
  resize: vertical;
}
.subject {
  font-weight: 600;
  overflow-wrap: anywhere;
}
.canvas {
  flex: 1;
  min-height: 17rem;
  background: var(--ui-color-background);
  border-radius: var(--ui-radius-md);
  border: 1px solid var(--ui-color-border);
  overflow: auto;
  display: flex;
}
.canvas > * {
  width: 100%;
  min-width: 640px;
  margin-inline: auto;
}
.mobile > * {
  width: 375px;
  min-width: 375px;
}
iframe {
  color-scheme: light;
  background: Canvas;
  border: none;
}
pre {
  padding: 1rem;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  background: var(--ui-color-surface);
  font: 0.8125rem/1.6 var(--ui-font-mono);
}
</style>
