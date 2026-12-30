<script setup lang="ts">
import { VButton, VModal } from '@halo-dev/components';
import { computed, ref } from 'vue';
import { problemOf, verifySend, type Draft } from '../api';
import { describe, useMessages } from '../messages';
import { parseSamples } from '../variables';

const props = defineProps<{
  name: string;
  draft: Draft;
  canEdit: boolean;
  exact: boolean;
  samples: string;
}>();
const emit = defineEmits<{ close: []; sent: [] }>();
const t = useMessages();
const recipient = ref('');
const mode = ref(props.canEdit ? 'draft' : 'saved');
const sending = ref(false);
const error = ref('');
const variables = computed(() => parseSamples(props.samples));

async function send() {
  if (sending.value || !variables.value) return;
  const draft = mode.value === 'draft';
  if (draft ? !props.canEdit : !props.exact) return;
  sending.value = true;
  error.value = '';
  try {
    const address = recipient.value.trim();
    await verifySend(props.name, {
      ...(draft ? props.draft : { language: props.draft.language }),
      ...(address ? { recipient: address } : {}),
      variables: variables.value,
    });
    emit('sent');
  } catch (e) {
    error.value = describe(problemOf(e), t.value);
  } finally {
    sending.value = false;
  }
}
</script>

<template>
  <VModal :title="t.sendTest" :before-close="() => !sending" mount-to-body @close="emit('close')">
    <form class="send" @submit.prevent="send">
      <label v-if="canEdit">
        <input v-model="mode" type="radio" value="draft" name="version" /> {{ t.sendDraft }}
      </label>
      <label>
        <input v-model="mode" type="radio" value="saved" name="version" :disabled="!exact" />
        {{ t.sendSaved }} · {{ draft.language }}
      </label>
      <label>
        {{ t.recipient }}
        <input
          v-model="recipient"
          type="email"
          autocomplete="off"
          :placeholder="t.myEmail"
          class="mt-input"
        />
      </label>
      <p v-if="!variables || error" class="mt-error" role="alert">
        {{ !variables ? t.invalidSamples : error }}
      </p>
      <div class="mt-actions">
        <VButton :disabled="sending" @click="emit('close')">{{ t.cancel }}</VButton>
        <VButton
          color="primary"
          native-type="submit"
          :loading="sending"
          :disabled="!variables || sending"
          >{{ t.send }}</VButton
        >
      </div>
    </form>
  </VModal>
</template>

<style scoped>
.send {
  display: grid;
  gap: 1rem;
  padding: 0.25rem;
  color: var(--ui-color-foreground);
  font-size: 0.875rem;
}
.send input[type='email'] {
  display: block;
  margin-top: 0.4rem;
}
.send label {
  cursor: pointer;
}
.send .mt-actions {
  justify-content: flex-end;
}
</style>
