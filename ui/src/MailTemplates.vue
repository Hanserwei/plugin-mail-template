<script setup lang="ts">
import { IconMessage, useComponentsI18n, VEmpty, VPageHeader } from '@halo-dev/components';
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { listSystemProperties, type SystemProperty } from './systemProperties';
import { messagesFor } from './messages';

const { locale } = useComponentsI18n();
const messages = computed(() => messagesFor(locale.value));
const properties = ref<SystemProperty[]>([]);
const failed = ref(false);
const controller = new AbortController();

onMounted(async () => {
  try {
    properties.value = await listSystemProperties(controller.signal);
  } catch {
    failed.value = !controller.signal.aborted;
  }
});
onUnmounted(() => controller.abort());
</script>

<template>
  <VPageHeader :title="messages.title">
    <template #icon><IconMessage /></template>
  </VPageHeader>
  <section class="mail-templates" :aria-label="messages.title">
    <template v-if="properties.length">
      <h2>{{ messages.properties }}</h2>
      <dl class="mail-templates__properties">
        <template v-for="property in properties" :key="property.name">
          <dt><code>{{ property.name }}</code> · {{ property.type }}</dt>
          <dd>{{ property.description }}</dd>
        </template>
      </dl>
    </template>
    <VEmpty v-else :title="messages.properties" :message="failed ? messages.failed : messages.loading">
      <template #image>
        <IconMessage class="mail-templates__icon" aria-hidden="true" />
      </template>
    </VEmpty>
  </section>
</template>

<style scoped>
.mail-templates {
  margin: 1rem;
  padding: 2rem 1rem;
  background: var(--ui-color-surface);
  color: var(--ui-color-foreground);
  border: 1px solid var(--ui-color-border);
  border-radius: var(--ui-radius-lg);
}

.mail-templates__properties {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 2fr);
  gap: 0.75rem 1rem;
  margin-top: 1rem;
  overflow-wrap: anywhere;
}

.mail-templates__icon {
  font-size: 3rem;
  color: var(--ui-color-foreground-muted);
}
</style>
