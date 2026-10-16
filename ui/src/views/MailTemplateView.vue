<script lang="ts" setup>
import type { ReasonType } from "@halo-dev/api-client";
import { utils } from "@halo-dev/ui-shared";
import { isAxiosError } from "axios";
import {Toast, VEmpty, VLoading, VButton, VSpace, Dialog} from "@halo-dev/components";
import {useMutation, useQuery, useQueryClient} from "@tanstack/vue-query";
import {computed, ref, toRefs, watch} from "vue";
import { EditorView } from "@codemirror/view";
import {Codemirror} from "vue-codemirror";
import type { LanguageSupport } from '@codemirror/language';
import { html } from '@codemirror/lang-html';
import TemplatePropertiesDetailModal from "@/components/TemplatePropertiesDetailModal.vue";
import { useEventListener,useLocalStorage } from "@vueuse/core";
import RiMenuUnfoldLine from '~icons/ri/menu-unfold-line?width=1.2em&height=1.2em';
import RiMenuFoldLine from '~icons/ri/menu-fold-line?width=1.2em&height=1.2em';
import MailTemplateStoreModal from "@/components/MailTemplateStoreModal.vue";
import type {ListedMailTemplate} from "@/types";
import { mailTemplateApi, mailTemplateQueryKeys, type MailTemplateDetail, type MailTemplatePatch } from "@/utils/mail-template-api";

const props = withDefaults(
  defineProps<{ reasonType?: ReasonType }>(),
  {
    reasonType: undefined
  }
);

const queryClient = useQueryClient();
const showSidebar = useLocalStorage("plugin-mail-template:show-sidebar", true)

const canManage = computed(() => utils.permission.has(["plugin:mail-template:manage"]));
const canVerify = computed(() => utils.permission.has(["plugin:mail-template:verify"]));
const retryAfterRestore = ref(false);
const propertiesDetailModal = ref(false);
const openMailTemplateStoreModal = ref(false);

const { reasonType } = toRefs(props);

const reasonTypeName = computed(() => {
  return reasonType.value?.metadata.name;
});

const detailQueryKey = computed(() => mailTemplateQueryKeys.detail(reasonTypeName.value));


const languages: Record<string, LanguageSupport> = {
  html: html()
};



const { data: value, isLoading, isFetching } = useQuery({
  queryKey: detailQueryKey,
  queryFn: ({ queryKey, signal }) => mailTemplateApi.get(queryKey[2]!, signal),
  enabled: computed(() => !!reasonTypeName.value),
  refetchOnWindowFocus: false,
});

const isUpdate = computed(() => value.value?.customized === true);

const template = ref({
  title:"",
  htmlBody:""
})

watch(value, (data) => {
  // Copy editable fields so typing cannot change the query cache.
  template.value = {
    title: data?.template?.spec?.template?.title || "",
    htmlBody: data?.template?.spec?.template?.htmlBody || "",
  };
}, { immediate: true });

const previewRef = ref(null);
const preview = ref(false);

const { mutate: save, isLoading: saveIsLoading } = useMutation({
  mutationKey: ["plugin-mail-template", "save"],
  mutationFn: ({ name, patch }: { name: string; patch: MailTemplatePatch }) =>
    mailTemplateApi.update(name, patch),
  // A just-deleted override may still own its name until reconciliation finishes.
  retry: (failureCount, error) => retryAfterRestore.value && failureCount < 4
    && isAxiosError(error) && error.response?.status === 409,
  retryDelay: (attempt) => Math.min(500 * 2 ** attempt, 4000),
  onSuccess(data, { name }) {
    retryAfterRestore.value = false;
    queryClient.setQueryData(mailTemplateQueryKeys.detail(name), data);
    queryClient.invalidateQueries({ queryKey: mailTemplateQueryKeys.list });
    Toast.success("保存成功");
  },
  onError(error) {
    if (isAxiosError(error) && error.response?.status === 409) {
      Toast.warning("模板正在还原或已被修改，请稍后重新保存。");
    }
  },
});

const { mutate: verifySend, isLoading: verifySendIsLoading } = useMutation({
  mutationKey: ["plugin-mail-template", "verify-send"],
  mutationFn: (name: string) => mailTemplateApi.verifySend(name),
  retry: false,
  onSuccess() {
    Toast.success("验证通知已提交");
  },
});

const { mutateAsync: restore, isLoading: restoreIsLoading } = useMutation({
  mutationKey: ["plugin-mail-template", "restore"],
  mutationFn: (name: string) => mailTemplateApi.restore(name),
  retry: false,
  async onSuccess(_, name) {
    retryAfterRestore.value = true;
    queryClient.setQueryData<MailTemplateDetail>(mailTemplateQueryKeys.detail(name), (data) =>
      data ? { ...data, template: null, customized: false } : undefined
    );
    await queryClient.invalidateQueries({ queryKey: mailTemplateQueryKeys.detail(name) });
    queryClient.invalidateQueries({ queryKey: mailTemplateQueryKeys.list });
    Toast.success("还原模板成功");
  },
});

const isBusy = computed(() => isFetching.value || saveIsLoading.value
  || restoreIsLoading.value || verifySendIsLoading.value);

const saveTemplate = () => {
  if (!canManage.value || !reasonTypeName.value || !value.value?.template || isBusy.value) return;
  save({ name: reasonTypeName.value, patch: { ...template.value } });
};

const verifyTemplate = () => {
  if (!canVerify.value || !reasonTypeName.value || !value.value?.template || isBusy.value) return;
  verifySend(reasonTypeName.value);
};

const restoreTemplate = () => {
  if (!canManage.value || !reasonTypeName.value || !isUpdate.value || isBusy.value) return;
  const name = reasonTypeName.value;
  Dialog.warning({
    title: "确定要恢复模板吗？",
    description: "恢复将现在设置的模板删掉，将无法恢复。",
    confirmType: "danger",
    confirmText: "确定",
    cancelText: "取消",
    onConfirm: async () => {
      if (!canManage.value || isBusy.value) return;
      await restore(name);
    },
  });
};

useEventListener("keydown", (e: KeyboardEvent) => {
  if (e.ctrlKey || e.metaKey) {
    if (e.key === "s") {
      e.preventDefault();
      saveTemplate()
    }
  }
})


const handleTemplateSelect = (selectedTemplate: ListedMailTemplate) => {
  if (!canManage.value || isBusy.value) return;
  
  // 例如：将选中模板的内容应用到当前编辑器
  if (selectedTemplate.mailTemplate.spec.htmlBody) {
    template.value.htmlBody = selectedTemplate.mailTemplate.spec.htmlBody;
  }
  
  // 关闭模态框
  openMailTemplateStoreModal.value = false;
};

const getIframeContent = () => {
  return `
    <!DOCTYPE html>
    ${template.value.htmlBody || ''}
  `;
};
</script>

<template>
  <div
    class=":uno: sticky top-0 z-10 flex h-12 items-center justify-between space-x-3 border-b bg-white px-2"
  >
    <VSpace>
      <div :class="[':uno: inline-flex cursor-pointer items-center justify-center rounded p-1.5 transition-all hover:bg-gray-100',{'bg-gray-100': !showSidebar}]"
           @click="showSidebar = !showSidebar"
      >
        <RiMenuFoldLine v-if="showSidebar" />
        <RiMenuUnfoldLine v-else />
      </div>
      <h2 class=":uno: font-semibold text-gray-900">
        {{ reasonType?.spec?.displayName }}
      </h2>
    </VSpace>
    <VSpace>
      <VButton
        v-if="canVerify"
        type="primary"
        :loading="verifySendIsLoading"
        :disabled="!value?.template || isBusy"
        size="sm"
        @click="verifyTemplate"
      >
        验证模板
      </VButton>
      <VButton
        v-if="canManage"
        :loading="restoreIsLoading"
        :disabled="!isUpdate || isBusy"
        size="sm"
        @click="restoreTemplate"
      >
        还原模板
      </VButton>
      <VButton
        v-if="canManage"
        type="secondary"
        :loading="saveIsLoading"
        :disabled="!value?.template || isBusy"
        size="sm"
        @click="saveTemplate"
      >
        保存
      </VButton>
    </VSpace>
  </div>
  <TemplatePropertiesDetailModal
    v-if="propertiesDetailModal && reasonType"
    :reason-type="reasonType"
    @close="propertiesDetailModal = false"
  />
  <MailTemplateStoreModal
    v-if="openMailTemplateStoreModal && reasonType && canManage"
    :reason-type="reasonType"
    @close="openMailTemplateStoreModal = false"
    @select="handleTemplateSelect"
  />
  <div class=":uno: h-full w-full" style="height: calc(-11rem + 100vh);">
    <VLoading v-if="isLoading"></VLoading>
    <Transition
      v-else-if="!value?.template"
      appear
      name="fade"
    >
      <VEmpty
        title="没有模板"
      ></VEmpty>
    </Transition>
    <Transition v-else name="fade" appear>
      <div class=":uno: h-full">
        <div class=":uno: flex h-10 items-center justify-between border-b px-2">
          <div class=":uno: flex gap-1 rounded">
            <input placeholder="输入 模板标题" v-model="template.title" :readonly="!canManage || saveIsLoading || restoreIsLoading" class=":uno: w-64 px-0 text-sm">
          </div>
          <VSpace>
            <VButton
              v-if="reasonType && canManage"
              size="sm"
              type="primary"
              :disabled="isBusy"
              @click="openMailTemplateStoreModal = true"
            >
              模版市场
            </VButton>
            <VButton
              v-if="reasonType"
              size="sm"
              @click="propertiesDetailModal = true"
            >
              模版参数
            </VButton>
            <VButton
              size="sm"
              @click="preview = !preview"
            >
              {{ preview ? "编辑" : "预览" }}
            </VButton>
          </VSpace>
        </div>
        <div class=":uno: h-full" v-show="!preview">
          <codemirror
            v-model="template.htmlBody"
            :disabled="!canManage || saveIsLoading || restoreIsLoading"
            :style="{ height: '100%'}"
            :autofocus="true"
            :indent-with-tab="true"
            :tab-size="2"
            :extensions="[
              languages.html,
              EditorView.lineWrapping,
            ]"
          />
        </div>
        <div class=":uno: h-full" v-show="preview">
          <VLoading v-if="isLoading" />
          <iframe
            v-else
            ref="previewRef"
            class=":uno: w-full h-full border-0"
            :srcdoc="getIframeContent()"
            sandbox="allow-same-origin"
          ></iframe>
        </div>
      </div>
    </Transition>
  </div>
</template>
