import js from '@eslint/js'
import vue from 'eslint-plugin-vue'
import { defineConfig, globalIgnores } from 'eslint/config'
import globals from 'globals'
import tseslint from 'typescript-eslint'

const MAP_INSTEAD = 'Keep data with keys from outside in a Map or a Set, a plain object lets a key such as __proto__ reach its prototype.'
const NO_MESSAGES = 'The pages take no messages from other windows, see V3.5.5.'
const NO_HTML = 'Text goes into the DOM as text, see V3.2.2.'
const CSP_FIXTURE = 'A spec takes test and expect from ./support/test, whose fixture fails a test on a violation of the CSP.'
const REKA_PARTS =
  'Of Reka UI only Dialog, AlertDialog and DropdownMenu style through the CSSOM alone; other parts create <style> elements, which the CSP blocks.'
const REKA_IMPORTS = { group: ['reka-ui', 'reka-ui/*'], allowImportNamePattern: '^(AlertDialog|Dialog|DropdownMenu)[A-Z]', message: REKA_PARTS }

export default defineConfig(
  globalIgnores(['**/dist/', '**/generated/', '**/node_modules/', 'e2e/test-results/', 'e2e/playwright-report/', 'e2e/fixtures/']),
  js.configs.recommended,
  tseslint.configs.strict,
  vue.configs['flat/essential'],
  {
    languageOptions: {
      globals: { ...globals.browser, ...globals.node },
    },
  },
  {
    files: ['**/*.vue'],
    languageOptions: { parserOptions: { parser: tseslint.parser } },
  },
  {
    rules: {
      eqeqeq: ['error', 'always'],
      'no-eval': 'error',
      'no-implied-eval': 'error',
      'no-new-func': 'error',
      'no-script-url': 'error',
      'vue/no-v-html': 'error',
      'vue/no-static-inline-styles': 'error',
      'no-restricted-imports': ['error', { patterns: [REKA_IMPORTS] }],
      // The primitives of @idp/ui are named as the design system names them; a template tells <Button> from <button> by its case.
      'vue/multi-word-component-names': ['error', { ignores: ['Badge', 'Banner', 'Button', 'Dialog', 'Drawer', 'Field', 'Logo', 'Menu', 'Meter', 'Section'] }],
      'no-restricted-syntax': [
        'error',
        { selector: "CallExpression[callee.property.name='addEventListener'][arguments.0.value='message']", message: NO_MESSAGES },
        { selector: "AssignmentExpression[left.property.name='onmessage']", message: NO_MESSAGES },
        { selector: 'AssignmentExpression[left.property.name=/^(inner|outer)HTML$/]', message: NO_HTML },
        { selector: "CallExpression[callee.property.name='insertAdjacentHTML']", message: NO_HTML },
        { selector: "CallExpression[callee.object.name='document'][callee.property.name=/^write(ln)?$/]", message: NO_HTML },
        { selector: 'TSIndexSignature', message: MAP_INSTEAD },
        { selector: "TSTypeReference[typeName.name='Record']", message: MAP_INSTEAD },
      ],
    },
  },
  {
    files: ['e2e/**/*.spec.ts'],
    rules: {
      'no-restricted-imports': [
        'error',
        { paths: [{ name: '@playwright/test', importNames: ['test', 'expect'], message: CSP_FIXTURE }], patterns: [REKA_IMPORTS] },
      ],
    },
  },
)
