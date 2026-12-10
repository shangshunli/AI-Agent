import { ref } from 'vue'

const STORAGE_KEY = 'ai-agent-theme'
const dark = ref(false)

function apply(value: boolean): void {
  dark.value = value
  document.documentElement.classList.toggle('dark', value)
}

export function initTheme(): void {
  apply(localStorage.getItem(STORAGE_KEY) === 'dark')
}

export function useTheme(): { dark: typeof dark; toggleTheme: () => void } {
  return {
    dark,
    toggleTheme(): void {
      apply(!dark.value)
      localStorage.setItem(STORAGE_KEY, dark.value ? 'dark' : 'light')
    }
  }
}
