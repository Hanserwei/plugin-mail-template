<script setup lang="ts">
import { IconMessage, useComponentsI18n, VEmpty, VPageHeader } from '@halo-dev/components';
import { computed } from 'vue';
import { messagesFor } from './messages';

const { locale } = useComponentsI18n();
const messages = computed(() => messagesFor(locale.value));
</script>

<template>
  <VPageHeader :title="messages.title">
    <template #icon><IconMessage /></template>
  </VPageHeader>
  <section class="mail-templates" :aria-label="messages.title">
    <VEmpty :title="messages.status" :message="messages.description">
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

.mail-templates__icon {
  font-size: 3rem;
  color: var(--ui-color-foreground-muted);
}
</style>
