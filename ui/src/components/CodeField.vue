<script setup lang="ts">
import { autocompletion } from '@codemirror/autocomplete';
import { defaultKeymap, history, historyKeymap, indentWithTab } from '@codemirror/commands';
import { html } from '@codemirror/lang-html';
import { HighlightStyle, syntaxHighlighting } from '@codemirror/language';
import { Compartment, EditorState, RangeSet } from '@codemirror/state';
import {
  Decoration,
  EditorView,
  GutterMarker,
  gutterLineClass,
  highlightActiveLine,
  highlightActiveLineGutter,
  keymap,
  lineNumbers,
} from '@codemirror/view';
import { tags } from '@lezer/highlight';
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { Problem, Property } from '../api';
import { insertion, variableCompletions } from '../variables';

const props = defineProps<{
  label: string;
  htmlMode?: boolean;
  readonly: boolean;
  variables: Property[];
  issue?: Problem;
}>();
const model = defineModel<string>({ required: true });
const emit = defineEmits<{ focus: [] }>();
const container = ref<HTMLElement>();
let view: EditorView | undefined;
const mode = new Compartment();
const location = new Compartment();

const highlighting = HighlightStyle.define([
  { tag: [tags.tagName, tags.angleBracket, tags.keyword], color: 'var(--ui-color-info-strong)' },
  {
    tag: [tags.attributeName, tags.propertyName, tags.number],
    color: 'var(--ui-color-warning-strong)',
  },
  { tag: [tags.attributeValue, tags.string], color: 'var(--ui-color-success-strong)' },
  { tag: tags.comment, color: 'var(--ui-color-foreground-muted)', fontStyle: 'italic' },
  { tag: tags.invalid, color: 'var(--ui-color-danger-strong)' },
]);

function settings() {
  return [
    EditorState.readOnly.of(props.readonly),
    EditorView.editable.of(!props.readonly),
    EditorView.contentAttributes.of({
      tabindex: '0',
      'aria-label': props.label,
      'aria-readonly': String(props.readonly),
    }),
  ];
}

onMounted(() => {
  view = new EditorView({
    parent: container.value,
    doc: model.value,
    extensions: [
      mode.of(settings()),
      location.of([]),
      lineNumbers(),
      highlightActiveLine(),
      highlightActiveLineGutter(),
      history(),
      EditorView.lineWrapping,
      keymap.of([...defaultKeymap, ...historyKeymap, indentWithTab]),
      props.htmlMode ? [html(), syntaxHighlighting(highlighting)] : [],
      autocompletion({
        override: [(context) => variableCompletions(context, props.variables, props.htmlMode)],
        icons: false,
      }),
      EditorView.domEventHandlers({ focus: () => emit('focus') }),
      EditorView.updateListener.of((update) => {
        if (update.docChanged) model.value = update.state.doc.toString();
      }),
    ],
  });
  markIssue();
});

watch(
  () => [props.readonly, props.label],
  () => {
    view?.dispatch({ effects: mode.reconfigure(settings()) });
  },
);
watch(model, (value) => {
  if (view && view.state.doc.toString() !== value) {
    view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: value } });
  }
});

class InvalidLine extends GutterMarker {
  elementClass = 'mt-invalid-line';
}

function markIssue() {
  if (!view) return;
  const issue = props.issue;
  if (!issue?.line) {
    view.dispatch({ effects: location.reconfigure([]) });
    return;
  }
  const line = view.state.doc.line(Math.max(1, Math.min(issue.line, view.state.doc.lines)));
  const cursor = Math.min(line.to, line.from + Math.max(0, (issue.column ?? 1) - 1));
  view.dispatch({
    effects: [
      location.reconfigure([
        gutterLineClass.of(RangeSet.of(new InvalidLine().range(line.from))),
        EditorView.decorations.of(
          Decoration.set([Decoration.line({ class: 'mt-invalid-line' }).range(line.from)]),
        ),
      ]),
      EditorView.scrollIntoView(cursor, { y: 'center' }),
    ],
    selection: { anchor: cursor },
  });
  view.focus();
}
watch(() => props.issue, markIssue, { flush: 'post' });

function insert(name: string) {
  if (!view || props.readonly) return;
  const { from } = view.state.selection.main;
  const prefix = view.state.sliceDoc(Math.max(0, from - 512), from);
  const value = insertion(name, props.htmlMode, prefix);
  view.dispatch({
    ...view.state.replaceSelection(value),
    userEvent: 'input',
    scrollIntoView: true,
  });
  view.focus();
}

defineExpose({ insert });
onBeforeUnmount(() => view?.destroy());
</script>

<template>
  <div ref="container" class="code-field" />
</template>

<style scoped>
.code-field {
  min-height: 0;
  min-width: 0;
  height: 100%;
  overflow: hidden;
}
.code-field :deep(.cm-editor) {
  height: 100%;
  outline: none;
  background: var(--ui-color-surface);
  color: var(--ui-color-foreground);
}
.code-field :deep(.cm-scroller) {
  font: 0.8125rem/1.75 var(--ui-font-mono);
  overflow: auto;
}
.code-field :deep(.cm-content) {
  padding-block: 0.8rem;
  caret-color: var(--ui-color-foreground);
}
.code-field :deep(.cm-line) {
  padding-inline: 0.8rem;
}
.code-field :deep(.cm-gutters) {
  background: var(--ui-color-surface-subtle);
  color: var(--ui-color-foreground-muted);
  border-color: var(--ui-color-border);
}
.code-field :deep(.cm-lineNumbers .cm-gutterElement) {
  min-width: 2.75rem;
  padding-inline: 0.7rem;
}
.code-field :deep(.cm-activeLine),
.code-field :deep(.cm-activeLineGutter) {
  background: var(--ui-color-surface-selected);
}
.code-field :deep(.mt-invalid-line) {
  background: var(--ui-color-danger-soft);
}
.code-field :deep(.cm-gutterElement.mt-invalid-line) {
  color: var(--ui-color-danger-strong);
  font-weight: 700;
}
.code-field :deep(.cm-tooltip) {
  background: var(--ui-color-surface-elevated);
  color: var(--ui-color-foreground);
  border: 1px solid var(--ui-color-border);
  border-radius: var(--ui-radius-md);
  box-shadow: var(--ui-shadow-sm);
}
.code-field :deep(.cm-tooltip-autocomplete ul li[aria-selected]) {
  background: var(--ui-color-primary-soft);
  color: var(--ui-color-primary-strong);
}
</style>
