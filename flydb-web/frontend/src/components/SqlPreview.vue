<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { EditorState, Compartment } from '@codemirror/state'
import { useI18n } from 'vue-i18n'
import { EditorView, keymap } from '@codemirror/view'
import { StreamLanguage, syntaxHighlighting, HighlightStyle } from '@codemirror/language'
import { standardSQL } from '@codemirror/legacy-modes/mode/sql'
import { tags } from '@lezer/highlight'
import { basicSetup } from 'codemirror'
const props = defineProps<{ text: string; label: string; editable?: boolean; disabled?: boolean }>()
const emit = defineEmits<{ 'update:text': [value: string]; save: [] }>()
const access = new Compartment()
function permissions() {
  const enabled = !!props.editable && !props.disabled
  return [EditorState.readOnly.of(!enabled), EditorView.editable.of(enabled)]
}
const root = ref<HTMLDivElement>()
const { locale } = useI18n()
const language = new Compartment()
const phrases = {
  Find: '查找',
  next: '下一个',
  previous: '上一个',
  all: '全部',
  'match case': '区分大小写',
  regexp: '正则表达式',
  'by word': '全词匹配',
  close: '关闭',
  'Go to line': '跳转到行',
  go: '跳转',
}
function localized() {
  return [
    EditorState.phrases.of(locale.value === 'zh-CN' ? phrases : {}),
    EditorView.contentAttributes.of({
      'aria-label': props.label,
      role: 'textbox',
      'aria-multiline': 'true',
      'aria-readonly': String(!props.editable),
      spellcheck: 'false',
      tabindex: '0',
    }),
  ]
}
let editor: EditorView | undefined
onMounted(() => {
  editor = new EditorView({
    parent: root.value,
    state: EditorState.create({
      doc: props.text,
      extensions: [
        basicSetup,
        access.of(permissions()),
        StreamLanguage.define(standardSQL),
        syntaxHighlighting(
          HighlightStyle.define([
            { tag: tags.keyword, color: 'var(--accent)' },
            { tag: tags.comment, color: 'var(--muted)' },
            { tag: [tags.number, tags.string], color: 'var(--warning)' },
          ]),
        ),
        keymap.of([
          {
            key: 'Mod-s',
            run: () => {
              if (!props.editable) return false
              if (!props.disabled) emit('save')
              return true
            },
          },
        ]),
        EditorView.updateListener.of((update) => {
          if (!props.editable || !update.docChanged) return
          // 保留所编辑脚本的换行风格，避免把整个版本的差异都变成换行修改。
          const separator = props.text.match(/\r\n|\r|\n/)?.[0] || '\n'
          const next = update.state.doc.toString().replace(/\n/g, separator)
          if (next !== props.text) emit('update:text', next)
        }),
        language.of(localized()),
        EditorView.theme({
          '&': { height: '100%', fontSize: '12px' },
          '.cm-scroller': { overflow: 'auto', fontFamily: 'monospace' },
          '.cm-content': { color: 'var(--text)' },
          '.cm-gutters': {
            backgroundColor: 'var(--surface)',
            color: 'var(--muted)',
            borderColor: 'var(--line)',
          },
          '.cm-activeLine': { backgroundColor: 'transparent' },
          '.cm-panels': { backgroundColor: 'var(--surface)', color: 'var(--text)' },
          '.cm-textfield': {
            backgroundColor: 'var(--canvas)',
            color: 'var(--text)',
            borderColor: 'var(--line)',
          },
          '.cm-button': { background: 'var(--surface)', color: 'var(--text)', borderColor: 'var(--line)' },
        }),
      ],
    }),
  })
})
watch(
  () => props.text,
  (text) => {
    if (editor && editor.state.doc.toString() !== text.replace(/\r\n?/g, '\n')) {
      editor.dispatch({
        changes: { from: 0, to: editor.state.doc.length, insert: text },
        selection: { anchor: 0 },
        scrollIntoView: true,
      })
      editor.scrollDOM.scrollTop = 0
    }
  },
)
watch([() => props.editable, () => props.disabled], () =>
  editor?.dispatch({ effects: access.reconfigure(permissions()) }),
)
watch([locale, () => props.label], () => editor?.dispatch({ effects: language.reconfigure(localized()) }))
onBeforeUnmount(() => editor?.destroy())
</script>
<template><div ref="root" class="sql-editor"></div></template>
