// A [data-copy-text] button copies its value; a [data-copy] button copies the element its value points at, or the code block it sits in.
// Added at load, not on the first click: screen readers skip a live region that appears with its message already in it.
const status = document.createElement('p');
status.className = 'visually-hidden';
status.setAttribute('role', 'status');
status.setAttribute('aria-live', 'polite');
document.body.append(status);

function announce(message: string) {
  // Cleared first so a second copy in a row is announced again.
  status.textContent = '';
  setTimeout(() => (status.textContent = message), 50);
}

document.addEventListener('click', async (event) => {
  const button = (event.target as Element | null)?.closest?.<HTMLButtonElement>('button[data-copy], button[data-copy-text]');
  if (!button) return;
  const selector = button.dataset.copy;
  const source = selector ? document.querySelector(selector) : button.closest('.code')?.querySelector('pre');
  const text = (button.dataset.copyText ?? source?.textContent)?.trim();
  if (!text) return;
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    announce('this browser blocked copying. allow clipboard access and try again.');
    return;
  }
  announce('copied.');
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
