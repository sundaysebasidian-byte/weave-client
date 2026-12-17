(() => {
  const preview = document.querySelector('.preview');
  const scenes = preview.querySelectorAll('.scene');
  const captions = preview.querySelectorAll('figcaption > div');
  const jump = preview.querySelector('figcaption a');
  const map = document.querySelector('.map');
  const explanations = map.querySelectorAll('p > span');

  function bindChoices(control, select) {
    const buttons = control.querySelectorAll('button');
    let current = 0;
    control.hidden = false;
    buttons.forEach((button, index) => {
      button.addEventListener('click', () => {
        if (current === index) return;
        buttons[current].setAttribute('aria-pressed', 'false');
        button.setAttribute('aria-pressed', 'true');
        control.style.setProperty('--position', index);
        select(button, current, index);
        current = index;
      });
    });
  }

  const walk = document.querySelector('.walk');
  bindChoices(walk, (button, from, to) => {
    jump.hash = button.dataset.step;
    preview.style.setProperty('--dir', Math.sign(to - from));
    scenes[from].hidden = captions[from].hidden = true;
    scenes[to].hidden = captions[to].hidden = false;
  });

  const meter = preview.querySelector('.meter');
  const rates = preview.querySelectorAll('.rates > span');
  meter.addEventListener('click', () => {
    const split = meter.getAttribute('aria-pressed') !== 'true';
    meter.setAttribute('aria-pressed', String(split));
    rates[0].hidden = split;
    rates[1].hidden = !split;
  });

  const steps = walk.querySelectorAll('button');
  preview.querySelectorAll('.advance').forEach((button, index) => {
    button.hidden = false;
    button.addEventListener('click', () => {
      steps[index + 1].click();
      scenes[index + 1].querySelector('button').focus({ preventScroll:true });
    });
  });

  // Reserve the largest panel's height without exposing inactive text to assistive technology.
  function showPanel(panels, active) {
    panels.forEach((panel, index) => panel.setAttribute('aria-hidden', String(index !== active)));
  }

  const examples = document.querySelectorAll('.examples > div');
  showPanel(examples, 0);
  bindChoices(document.querySelector('.lab .switches'), (button, from, to) => {
    showPanel(examples, to);
  });

  bindChoices(map.querySelector('.switches'), (button, from, to) => {
    map.dataset.mode = button.dataset.route;
    map.style.setProperty('--dir', Math.sign(to - from));
    showPanel(explanations, to);
  });
})();
