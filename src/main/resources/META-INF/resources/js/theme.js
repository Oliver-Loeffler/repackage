// Loaded before the page is painted, so that the theme does not flash.
(() => {
  const root = document.documentElement;
  const preferred = matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'darcula';
  root.dataset.theme = localStorage.getItem('theme') ?? preferred;

  document.addEventListener('DOMContentLoaded', () => {
    const button = document.getElementById('theme-toggle');
    const label = () => {
      button.textContent = root.dataset.theme === 'light' ? 'Darcula' : 'IntelliJ Light';
    };
    label();
    button.addEventListener('click', () => {
      root.dataset.theme = root.dataset.theme === 'light' ? 'darcula' : 'light';
      localStorage.setItem('theme', root.dataset.theme);
      label();
    });
  });
})();
