(() => {
  const steps = [...document.querySelectorAll('.walk button')];
  const scenes = document.querySelectorAll('.scene');
  const chapters = [...document.querySelectorAll('.contents a')];
  const captions = document.querySelectorAll('.preview figcaption > div');
  const jump = document.querySelector('.preview a');
  document.querySelector('.walk').hidden = false;
  for (const step of steps) {
    step.addEventListener('click', () => {
      jump.hash = step.dataset.step;
      steps.forEach((button, i) => {
        button.setAttribute('aria-pressed', String(button === step));
        captions[i].hidden = button !== step;
        scenes[i].hidden = button !== step;
      });
    });
  }
  // Static paths stay crisp on resize. Only the short highlight moves.
  function weave(selector, count, geometry) {
    const group = document.querySelector(selector);
    for (let i = 0; i < count; i++) {
      const t = i / (count - 1);
      const line = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      line.setAttribute('d', geometry(t));
      line.setAttribute('opacity', 0.26 + 0.52 * t);
      group.append(line);
      if (i === count - 2) {
        const spark = line.cloneNode();
        spark.classList.add('spark');
        spark.setAttribute('stroke', 'var(--paper)');
        spark.setAttribute('stroke-width', '2.2');
        spark.setAttribute('pathLength', '1');
        group.append(spark);
      }
    }
  }
  weave('.threads', 22, t =>
    `M0 ${295 - 135*t} C165 ${-60 + 400*t} 226 ${455 - 84*t} 410 255 S635 ${-120 + 410*t} 780 ${233 - 94*t}`);
  weave('.traces', 14, t =>
    `M0 ${192 + 176*t} C136 ${438 - 265*t} 230 ${50 + 40*t} 380 213 S626 ${522 - 245*t} 780 ${220 + 115*t}`);

  const map = document.querySelector('.map');
  const routes = map.querySelectorAll('button');
  const explanations = map.querySelectorAll('p > span');
  map.querySelector('.switches').hidden = false;
  for (const route of routes) {
    route.addEventListener('click', () => {
      map.dataset.mode = route.dataset.route;
      routes.forEach((button, i) => {
        button.setAttribute('aria-pressed', String(button === route));
        explanations[i].hidden = button !== route;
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
