(() => {
  const steps = [...document.querySelectorAll('.walk button')];
  const scenes = document.querySelectorAll('.scene');
  const chapters = [...document.querySelectorAll('.contents a')];
  const jump = document.querySelector('.preview a');
  document.querySelector('.walk').hidden = false;
  for (const step of steps) {
    step.addEventListener('click', () => {
      jump.hash = step.dataset.step;
      steps.forEach((button, i) => {
        button.setAttribute('aria-pressed', String(button === step));
        scenes[i].hidden = button !== step;
      });
    });
  }
  const sections = chapters.map(link => document.getElementById(link.hash.slice(1)));
  function markChapter() {
    const end = window.innerHeight + window.scrollY >= document.documentElement.scrollHeight - 2;
    let current = 0;
    sections.forEach((section, i) => {
      if (end || section.getBoundingClientRect().top <= window.innerHeight * 0.34) current = i;
    });
    chapters.forEach((link, i) => {
      if (i === current) link.setAttribute('aria-current', 'location');
      else link.removeAttribute('aria-current');
    });
  }
  window.addEventListener('scroll', markChapter, { passive:true });
  window.addEventListener('resize', markChapter);
  markChapter();
})();
