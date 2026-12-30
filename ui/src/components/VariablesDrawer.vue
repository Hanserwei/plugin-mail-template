<script setup lang="ts">
import { VButton, VDrawer } from '@halo-dev/components';
import { computed, ref } from 'vue';
import type { Property } from '../api';
import { useMessages } from '../messages';
import { expression } from '../variables';

const props = defineProps<{
  system: Property[];
  notification: Property[];
  readonly: boolean;
  failed: boolean;
}>();
const visible = defineModel<boolean>('visible', { required: true });
const emit = defineEmits<{ insert: [name: string]; reload: [] }>();
const t = useMessages();
const copied = ref('');
const copyFailed = ref(false);
const sections = computed(() => [
  { title: t.value.notification, properties: props.notification },
  { title: t.value.system, properties: props.system },
]);

async function copy(name: string) {
  try {
    await navigator.clipboard.writeText(expression(name));
    copied.value = name;
    copyFailed.value = false;
  } catch {
    copyFailed.value = true;
  }
}

function insert(name: string) {
  if (props.readonly) return;
  visible.value = false;
  emit('insert', name);
}
</script>

<template>
  <VDrawer v-model:visible="visible" :title="t.variables" size="min(27rem, 100vw)">
    <div class="variables">
      <p v-if="copyFailed" role="alert">{{ t.copyFailed }}</p>
      <template v-for="section in sections" :key="section.title">
        <section v-if="section.properties.length">
          <h3>{{ section.title }}</h3>
          <div v-for="property in section.properties" :key="property.name" class="variable">
            <div>
              <code>{{ expression(property.name) }}</code>
              <small>{{ property.type }}</small>
              <p>{{ property.description }}</p>
            </div>
            <div class="tools">
              <VButton size="xs" @click="copy(property.name)">{{
                copied === property.name ? t.copied : t.copy
              }}</VButton>
              <VButton
                v-if="!readonly"
                color="primary"
                variant="soft"
                size="xs"
                :data-insert="property.name"
                @click="insert(property.name)"
                >{{ t.insert }}</VButton
              >
            </div>
          </div>
        </section>
      </template>
      <div v-if="failed" role="alert">
        {{ t.failed }} <VButton size="sm" @click="emit('reload')">{{ t.reload }}</VButton>
      </div>
    </div>
  </VDrawer>
</template>

<style scoped>
.variables {
  display: grid;
  gap: 1.5rem;
  color: var(--ui-color-foreground);
  font-size: 0.875rem;
}
h3 {
  font-weight: 600;
  margin-bottom: 0.25rem;
}
.variable,
.tools {
  display: flex;
  align-items: center;
  gap: 0.5rem;
}
.variable {
  justify-content: space-between;
  padding-block: 0.85rem;
  border-bottom: 1px solid var(--ui-color-border);
  overflow-wrap: anywhere;
}
code {
  font: 0.8125rem/1.5 var(--ui-font-mono);
  color: var(--ui-color-primary-strong);
}
small,
p {
  color: var(--ui-color-foreground-muted);
  font-size: 0.75rem;
}
small {
  margin-left: 0.5rem;
}
</style>
