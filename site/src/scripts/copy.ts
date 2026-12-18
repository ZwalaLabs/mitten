// A [data-copy] button copies the element its value points at, or the code block it sits in.
document.addEventListener('click', async (event) => {
  const button = (event.target as Element | null)?.closest?.<HTMLButtonElement>('button[data-copy]');
  if (!button) return;
  const selector = button.dataset.copy;
  const source = selector ? document.querySelector(selector) : button.closest('.code')?.querySelector('pre');
  const text = source?.textContent?.trim();
  if (!text) return;
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    return;
  }
  const label = button.querySelector('.copy-label') ?? button;
  const idle = button.dataset.idle ?? label.textContent ?? 'copy';
  button.dataset.idle = idle;
  label.textContent = 'copied.';
  button.toggleAttribute('data-copied', true);
  clearTimeout(Number(button.dataset.timer));
  button.dataset.timer = String(
    setTimeout(() => {
      label.textContent = idle;
      button.removeAttribute('data-copied');
    }, 2000),
  );
});
