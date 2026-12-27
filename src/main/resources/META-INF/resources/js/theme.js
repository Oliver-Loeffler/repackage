// Loaded before the page is painted, so that the theme does not flash.
(() => {
  const KEY = 'theme';
  const system = matchMedia('(prefers-color-scheme: dark)');
  const systemTheme = () => system.matches ? 'dark' : 'light';

  function apply() {
    const stored = localStorage.getItem(KEY);
    const theme = ['dark', 'light'].includes(stored) ? stored : systemTheme();
    document.documentElement.dataset.bsTheme = theme;
    const toggle = document.getElementById('dark-mode');
    if (toggle) {
      toggle.checked = theme === 'dark';
    }
  }

  apply();
  system.addEventListener('change', apply);
  document.addEventListener('DOMContentLoaded', () => {
    apply();
    document.getElementById('dark-mode')?.addEventListener('change', event => {
      const theme = event.target.checked ? 'dark' : 'light';
      // Only a deviation from the system is stored. Otherwise the page continues to follow the system.
      if (theme === systemTheme()) {
        localStorage.removeItem(KEY);
      } else {
        localStorage.setItem(KEY, theme);
      }
      apply();
    });
  });
})();
