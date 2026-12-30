<script setup lang="ts">
import { diffLines } from 'diff';
import { computed } from 'vue';
import { contentOf, type Detail, type Draft } from '../api';
import { useMessages } from '../messages';

const props = defineProps<{ detail: Detail; draft: Draft }>();
const t = useMessages();
const fields = ['title', 'htmlBody', 'rawBody'] as const;
const base = computed(() => {
  const { defaultTemplate, customized, template, sourceLanguage } = props.detail;
  if (defaultTemplate) return { ...contentOf(defaultTemplate), language: defaultTemplate.language };
  if (!customized && template)
    return { ...contentOf(template.spec.template), language: sourceLanguage };
});
const changes = computed(() => {
  const original = base.value;
  if (!original) return [];
  return fields
    .filter((field) => original[field] !== props.draft[field])
    .map((field) => {
      const before = original[field];
      const after = props.draft[field];
      // Bound the cost of comparing large, completely different email sources.
      const chunks = diffLines(before, after, { timeout: 100, maxEditLength: 2000 }) ?? [
        { value: before, removed: true, added: false },
        { value: after, added: true, removed: false },
      ];
      return { field, chunks };
    });
});
</script>

<template>
  <section class="diff" :aria-label="t.diff">
    <p v-if="!base" class="mt-empty">{{ t.noBase }}</p>
    <template v-else>
      <div class="legend">
        <span class="removed">− {{ t.base }} · {{ base.language }}</span>
        <span class="added"
          >+ {{ detail.savedOverride ? t.savedOverride : t.current }} · {{ draft.language }}</span
        >
      </div>
      <p v-if="!changes.length" class="mt-empty">{{ t.same }}</p>
      <article v-for="{ field, chunks } in changes" :key="field">
        <h3>{{ field === 'title' ? t.subject : t[field] }}</h3>
        <div
          v-for="(chunk, index) in chunks"
          :key="index"
          class="change"
          :class="{ added: chunk.added, removed: chunk.removed }"
        >
          <span>{{ chunk.added ? '+' : chunk.removed ? '−' : '' }}</span>
          <pre>{{ chunk.value }}</pre>
        </div>
      </article>
    </template>
  </section>
</template>

<style scoped>
.diff {
  padding: 1rem;
  overflow: auto;
}
.legend {
  display: flex;
  gap: 1rem;
  flex-wrap: wrap;
  font-size: 0.8125rem;
}
.legend span {
  padding: 0.2rem 0.5rem;
  border-radius: var(--ui-radius-sm);
}
article {
  border: 1px solid var(--ui-color-border);
  border-radius: var(--ui-radius-md);
  overflow: hidden;
  margin-top: 1rem;
}
h3 {
  padding: 0.5rem 0.75rem;
  background: var(--ui-color-surface-subtle);
  font-weight: 600;
}
.change {
  display: grid;
  grid-template-columns: 2rem minmax(0, 1fr);
  font: 0.8125rem/1.8 var(--ui-font-mono);
}
.change span {
  text-align: center;
  user-select: none;
}
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: inherit;
}
.added {
  background: var(--ui-color-success-soft);
  color: var(--ui-color-success-strong);
}
.removed {
  background: var(--ui-color-danger-soft);
  color: var(--ui-color-danger-strong);
}
</style>
