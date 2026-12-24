'use strict';

(() => {
  const node = id => document.getElementById(id);
  const frame = node('system');
  const loading = node('loading');
  const draft = node('draft');
  let timer;

  function waitForFrame() {
    clearTimeout(timer);
    loading.hidden = false;
    loading.textContent = 'טוען את מערכת המשגיחים…';
    timer = setTimeout(() => {
      loading.textContent = 'הטעינה מתעכבת. אפשר לפתוח את המערכת בחלון נפרד.';
    }, 12000);
  }

  // A frame load only means a page was opened. The official site owns login and reporting.
  frame.addEventListener('load', () => {
    clearTimeout(timer);
    loading.hidden = true;
  });
  waitForFrame();
  window.addEventListener('load', () => {
    clearTimeout(timer);
    loading.hidden = true;
  }, { once: true });

  node('refresh').addEventListener('click', () => {
    waitForFrame();
    frame.src = node('inspector').href;
  });
  node('missed').addEventListener('click', () => draft.showModal());
  node('close').addEventListener('click', () => draft.close());
  node('expand').addEventListener('click', () => {
    const expanded = document.body.classList.toggle('expanded');
    node('expand').textContent = expanded ? 'חזרה לתצוגה הרגילה' : 'הגדלת אזור העבודה';
    node('expand').setAttribute('aria-pressed', String(expanded));
    node('restore').hidden = !expanded;
    if (expanded) node('restore').focus();
    else node('expand').focus();
  });
  node('restore').addEventListener('click', () => node('expand').click());
})();
