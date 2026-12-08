if (!matchMedia('(prefers-reduced-motion: reduce)').matches && 'IntersectionObserver' in window) {
  const io = new IntersectionObserver((entries) => {
    for (const { isIntersecting, target } of entries) {
      if (!isIntersecting) continue;
      io.unobserve(target);
      const el = target as HTMLElement;
      const items = el.dataset.reveal === 'stagger' ? ([...el.children] as HTMLElement[]) : [el];
      items.forEach((item, i) => {
        item.animate([{ opacity: 0, transform: 'translateY(32px)' }, { opacity: 1, transform: 'none' }], {
          duration: 600, delay: i * 80, fill: 'backwards', easing: getComputedStyle(item).getPropertyValue('--spring') || 'ease-out',
        });
        item.style.removeProperty('opacity');
      });
    }
  }, { threshold: 0.15 });
  for (const group of document.querySelectorAll<HTMLElement>('[data-reveal]')) {
    if (group.getBoundingClientRect().top < innerHeight) continue;
    const items = group.dataset.reveal === 'stagger' ? ([...group.children] as HTMLElement[]) : [group];
    items.forEach((item) => (item.style.opacity = '0'));
    io.observe(group);
  }
}
