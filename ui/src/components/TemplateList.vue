<script setup lang="ts">
import { IconRefreshLine, IconSearch, VButton } from '@halo-dev/components';
import { computed, ref } from 'vue';
import type { Detail } from '../api';
import { useMessages } from '../messages';
import { customizedLanguages, firstLanguage } from '../useWorkbench';

const props = defineProps<{
  rows: Detail[];
  selected: string;
  loading: boolean;
  disabled: boolean;
  reading: boolean;
}>();
defineEmits<{ select: [name: string, language?: string]; reload: [] }>();
const t = useMessages();
const search = ref('');
const filters = ['all', 'custom', 'base'] as const;
const filter = ref<(typeof filters)[number]>('all');
const filtered = computed(() => {
  const query = search.value.trim().toLowerCase();
  return props.rows.filter((row) => {
    const { metadata, spec } = row.reasonType;
    const custom = customizedLanguages(row).length > 0;
    return (
      (filter.value === 'all' || (filter.value === 'custom') === custom) &&
      [metadata.name, spec?.displayName, spec?.description].some((s) =>
        s?.toLowerCase().includes(query),
      )
    );
  });
});
</script>

<template>
  <aside class="catalog" :aria-label="t.reasons">
    <header>
      <div class="mt-row">
        <h2>
          {{ t.reasons }} <span class="mt-muted">{{ filtered.length }}</span>
        </h2>
        <VButton
          :label="t.reload"
          variant="ghost"
          size="sm"
          shape="circle"
          :disabled="disabled || reading"
          data-testid="reload"
          @click="$emit('reload')"
        >
          <template #icon><IconRefreshLine /></template>
        </VButton>
      </div>
      <label class="search">
        <IconSearch aria-hidden="true" />
        <input
          v-model="search"
          type="search"
          class="mt-input"
          :placeholder="t.search"
          :aria-label="t.search"
        />
      </label>
      <div class="mt-switch">
        <button
          v-for="key in filters"
          :key="key"
          :aria-pressed="key === filter"
          :data-testid="'filter-' + key"
          @click="filter = key"
        >
          {{ t[key] }}
        </button>
      </div>
    </header>
    <div class="results">
      <p v-if="loading || !filtered.length" class="mt-empty">{{ loading ? t.loading : t.empty }}</p>
      <button
        v-for="row in filtered"
        :key="row.reasonType.metadata.name"
        class="reason"
        :aria-current="selected === row.reasonType.metadata.name"
        :data-reason="row.reasonType.metadata.name"
        :disabled="disabled"
        @click="$emit('select', row.reasonType.metadata.name, firstLanguage(row))"
      >
        <span class="mt-row">
          <strong>{{ row.reasonType.spec?.displayName || row.reasonType.metadata.name }}</strong>
          <span v-if="customizedLanguages(row).length" class="mt-badge">{{ t.custom }}</span>
        </span>
        <span class="description" :title="row.reasonType.spec?.description">{{
          row.reasonType.spec?.description || row.reasonType.metadata.name
        }}</span>
        <span v-if="row.availableLanguages.length > 1" class="languages">{{
          row.availableLanguages.join(' · ')
        }}</span>
      </button>
    </div>
  </aside>
</template>

<style scoped>
.catalog {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
header {
  display: grid;
  gap: 0.75rem;
  padding: 1rem;
  border-bottom: 1px solid var(--ui-color-border);
}
h2 {
  font-weight: 600;
  font-size: 0.9375rem;
}
h2 span {
  margin-left: 0.25rem;
  font-size: 0.8125rem;
  font-weight: 400;
}
.search {
  position: relative;
  display: block;
}
.search svg {
  position: absolute;
  top: 50%;
  left: 0.65rem;
  transform: translateY(-50%);
  color: var(--ui-color-foreground-muted);
}
.search input {
  padding-left: 2rem;
}
.results {
  padding: 0.5rem;
  overflow: auto;
}
.reason {
  display: grid;
  width: 100%;
  gap: 0.3rem;
  text-align: left;
  padding: 0.8rem;
  border-radius: var(--ui-radius-lg);
  overflow-wrap: anywhere;
}
.reason:hover {
  background: var(--ui-color-surface-hover);
}
.reason[aria-current='true'] {
  background: var(--ui-color-primary-soft);
  box-shadow: inset 3px 0 var(--ui-color-primary);
}
.reason strong {
  font-size: 0.875rem;
  font-weight: 600;
}
.description {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  font-size: 0.8125rem;
  color: var(--ui-color-foreground-secondary);
}
.reason[aria-current='true'] .description {
  -webkit-line-clamp: unset;
}
.languages {
  color: var(--ui-color-foreground-muted);
  font: 0.75rem/1.4 var(--ui-font-mono);
}
@media (max-width: 800px) {
  .results {
    max-height: 12rem;
  }
  header {
    gap: 0.5rem;
    padding: 0.75rem;
  }
}
</style>
