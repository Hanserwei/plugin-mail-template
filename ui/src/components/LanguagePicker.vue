<script setup lang="ts">
import { IconAddCircle, VButton, VModal } from '@halo-dev/components';
import { computed, ref } from 'vue';
import type { Detail } from '../api';
import { useMessages } from '../messages';
import { customizedLanguages } from '../useWorkbench';

const props = defineProps<{ detail: Detail; canManage: boolean; disabled: boolean }>();
const emit = defineEmits<{ select: [language: string] }>();
const t = useMessages();
const adding = ref(false);
const language = ref('');
const languages = computed(() => [
  ...new Set([props.detail.targetLanguage, ...props.detail.availableLanguages]),
]);
const languageKey = /^[a-z]{2,8}(?:_(?:[A-Z]{2}|[0-9]{3})?(?:-[a-zA-Z0-9_]+)?)?$/;
function isStandard(key: string) {
  return languageKey.test(key) && !key.endsWith('_');
}

function change(event: Event) {
  const select = event.target as HTMLSelectElement;
  const key = select.value;
  select.value = props.detail.targetLanguage;
  emit('select', key);
}

function add() {
  if (!isStandard(language.value) || !props.canManage) return;
  adding.value = false;
  emit('select', language.value);
}
</script>

<template>
  <div class="picker">
    <div class="mt-actions">
      <label class="mt-muted" for="mail-language">{{ t.language }}</label>
      <select
        id="mail-language"
        class="mt-input"
        :value="detail.targetLanguage"
        :disabled="disabled"
        @change="change"
      >
        <option v-for="key in languages" :key="key" :value="key">
          {{ key }}{{ customizedLanguages(detail).includes(key) ? ' · ' + t.custom : '' }}
        </option>
      </select>
      <VButton
        v-if="canManage"
        :label="t.addLanguage"
        size="sm"
        variant="ghost"
        :disabled="disabled"
        data-testid="add-language"
        @click="
          language = '';
          adding = true;
        "
      >
        <template #icon><IconAddCircle /></template>
      </VButton>
    </div>
    <small v-if="!isStandard(detail.targetLanguage)" class="mt-muted">{{ t.legacyLanguage }}</small>
    <VModal v-if="adding && canManage" :title="t.addLanguage" mount-to-body @close="adding = false">
      <form class="new-language" @submit.prevent="add">
        <input
          v-model.trim="language"
          class="mt-input"
          maxlength="128"
          required
          :aria-label="t.language"
          placeholder="zh_CN"
        />
        <p class="mt-muted">{{ t.languageHint }}</p>
        <VButton color="primary" native-type="submit" :disabled="!isStandard(language)">{{
          t.switch
        }}</VButton>
      </form>
    </VModal>
  </div>
</template>

<style scoped>
select.mt-input {
  width: auto;
  max-width: min(14rem, 60vw);
  cursor: pointer;
}
.new-language {
  display: grid;
  gap: 0.85rem;
  font-size: 0.875rem;
}
.picker {
  font-size: 0.8125rem;
}
</style>
