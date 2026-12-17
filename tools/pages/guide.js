(() => {
  const preview = document.querySelector('.preview');
  const scenes = preview.querySelectorAll('.scene');
  const captions = preview.querySelectorAll('figcaption > div');
  const jump = preview.querySelector('a');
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
        select(button, current, index);
        current = index;
      });
    });
  }

  bindChoices(document.querySelector('.walk'), (button, from, to) => {
    jump.hash = button.dataset.step;
    preview.style.setProperty('--dir', Math.sign(to - from));
    scenes[from].hidden = captions[from].hidden = true;
    scenes[to].hidden = captions[to].hidden = false;
  });

  bindChoices(map.querySelector('.switches'), (button, from, to) => {
    map.dataset.mode = button.dataset.route;
    map.style.setProperty('--dir', Math.sign(to - from));
    map.style.setProperty('--position', to);
    explanations[from].hidden = true;
    explanations[to].hidden = false;
  });
})();
